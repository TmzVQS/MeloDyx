import Foundation

/// Téléchargement d'un flux audio par tranches (comme yt-dlp) : YouTube ralentit fortement
/// une lecture d'une traite, mais sert vite des tranches de quelques mégaoctets.
public enum ChunkedDownload {

    // Au-delà de 2 000 000 d'octets par requête, YouTube répond 403.
    public static let chunkSize: Int64 = 1_000_000

    /// Écrit le flux dans `destination` (remplacé s'il existe). `progress` reçoit 0…1.
    public static func fetch(_ stream: InnerTube.AudioStream, to destination: URL, session: URLSession = .shared,
                             parallel: Int = 4, progress: (@Sendable (Double) -> Void)? = nil) async throws {
        let fm = FileManager.default
        try? fm.removeItem(at: destination)
        try fm.createDirectory(at: destination.deletingLastPathComponent(), withIntermediateDirectories: true)
        let part = destination.appendingPathExtension("part")
        try? fm.removeItem(at: part)
        // Échec ou annulation : pas de fichier partiel laissé derrière
        defer { try? fm.removeItem(at: part) }

        var total = stream.contentLength
        if total <= 0 { total = try await probeLength(stream, session: session) }
        guard total > 0 else { throw InnerTube.Failure.noAudio }

        fm.createFile(atPath: part.path, contents: nil)
        let handle = try FileHandle(forWritingTo: part)
        defer { try? handle.close() }
        try handle.truncate(atOffset: UInt64(total))

        let ranges: [(Int64, Int64)] = stride(from: Int64(0), to: total, by: Int(chunkSize)).map { ($0, min($0 + chunkSize, total) - 1) }
        let writer = Writer(handle: handle, total: total, progress: progress)

        try await withThrowingTaskGroup(of: Void.self) { group in
            var next = 0
            func add() {
                guard next < ranges.count else { return }
                let (start, end) = ranges[next]
                next += 1
                group.addTask {
                    let data = try await chunk(stream, start: start, end: end, session: session)
                    try await writer.write(data, at: start)
                }
            }
            for _ in 0..<min(parallel, ranges.count) { add() }
            while try await group.next() != nil { add() }
        }
        try handle.synchronize()
        try handle.close()
        try fm.moveItem(at: part, to: destination)
    }

    /// Une tranche, avec 3 nouvelles tentatives en cas de coupure.
    static func chunk(_ stream: InnerTube.AudioStream, start: Int64, end: Int64, session: URLSession) async throws -> Data {
        var lastError: Error = InnerTube.Failure.http(0)
        for attempt in 0..<4 {
            if attempt > 0 { try await Task.sleep(nanoseconds: UInt64(attempt) * 800_000_000) }
            try Task.checkCancellation()
            var req = URLRequest(url: stream.url)
            req.setValue("bytes=\(start)-\(end)", forHTTPHeaderField: "Range")
            req.setValue(stream.userAgent, forHTTPHeaderField: "User-Agent")
            req.timeoutInterval = 30
            do {
                let (data, resp) = try await session.data(for: req)
                let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
                if code == 206 || code == 200, Int64(data.count) == end - start + 1 { return data }
                lastError = InnerTube.Failure.http(code)
                if code == 403 { break }
            } catch {
                lastError = error
            }
        }
        throw lastError
    }

    static func probeLength(_ stream: InnerTube.AudioStream, session: URLSession) async throws -> Int64 {
        var req = URLRequest(url: stream.url)
        req.setValue("bytes=0-0", forHTTPHeaderField: "Range")
        req.setValue(stream.userAgent, forHTTPHeaderField: "User-Agent")
        let (_, resp) = try await session.data(for: req)
        guard let h = resp as? HTTPURLResponse,
              let range = h.value(forHTTPHeaderField: "Content-Range"), let slash = range.lastIndex(of: "/") else { return 0 }
        return Int64(range[range.index(after: slash)...]) ?? 0
    }

    private actor Writer {
        let handle: FileHandle
        let total: Int64
        let progress: (@Sendable (Double) -> Void)?
        var done: Int64 = 0
        init(handle: FileHandle, total: Int64, progress: (@Sendable (Double) -> Void)?) {
            self.handle = handle; self.total = total; self.progress = progress
        }
        func write(_ data: Data, at offset: Int64) throws {
            try handle.seek(toOffset: UInt64(offset))
            try handle.write(contentsOf: data)
            done += Int64(data.count)
            progress?(Double(done) / Double(total))
        }
    }
}
