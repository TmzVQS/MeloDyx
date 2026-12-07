import Foundation

/// Accès souple aux réponses JSON de YouTube : un chemin absent donne nil, jamais une erreur.
public struct JSON: @unchecked Sendable {
    public let raw: Any?

    public init(_ raw: Any?) { self.raw = raw }

    public init(data: Data) throws {
        raw = try JSONSerialization.jsonObject(with: data, options: [.fragmentsAllowed])
    }

    public subscript(_ key: String) -> JSON { JSON((raw as? [String: Any])?[key]) }
    public subscript(_ index: Int) -> JSON {
        guard let a = raw as? [Any], index >= 0, index < a.count else { return JSON(nil) }
        return JSON(a[index])
    }

    /// Suit un chemin « a.b.0.c » (les nombres sont des indices).
    public func at(_ path: String) -> JSON {
        path.split(separator: ".").reduce(self) { j, k in
            if let i = Int(k) { return j[i] }
            return j[String(k)]
        }
    }

    public var string: String? { raw as? String }
    public var int: Int? { (raw as? NSNumber)?.intValue ?? (raw as? String).flatMap { Int($0) } }
    public var bool: Bool? { raw as? Bool }
    public var array: [JSON] { (raw as? [Any])?.map(JSON.init) ?? [] }
    public var dict: [String: Any]? { raw as? [String: Any] }
    public var isNull: Bool { raw == nil || raw is NSNull }
    public var keys: [String] { dict.map { Array($0.keys) } ?? [] }

    /// Premier sous-élément (en profondeur) qui a cette clé.
    public func find(_ key: String) -> JSON? {
        if let d = raw as? [String: Any] {
            if let v = d[key] { return JSON(v) }
            for v in d.values { if let f = JSON(v).find(key) { return f } }
        } else if let a = raw as? [Any] {
            for v in a { if let f = JSON(v).find(key) { return f } }
        }
        return nil
    }

    /// Tous les sous-éléments (en profondeur) qui ont cette clé, dans l'ordre du document.
    public func findAll(_ key: String) -> [JSON] {
        var out: [JSON] = []
        collect(key, into: &out)
        return out
    }

    private func collect(_ key: String, into out: inout [JSON]) {
        if let d = raw as? [String: Any] {
            if let v = d[key] { out.append(JSON(v)) }
            for (k, v) in d where k != key { JSON(v).collect(key, into: &out) }
        } else if let a = raw as? [Any] {
            for v in a { JSON(v).collect(key, into: &out) }
        }
    }

    /// Texte d'un objet { runs: [{text}] } ou { simpleText }.
    public var text: String? {
        if let s = self["simpleText"].string { return s }
        let runs = self["runs"].array
        guard !runs.isEmpty else { return nil }
        return runs.compactMap { $0["text"].string }.joined()
    }

    public var runs: [JSON] { self["runs"].array }
}
