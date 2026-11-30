/*
 * Adapté de NewPipe (https://github.com/TeamNewPipe/NewPipe)
 * Copyright (C) NewPipe contributors — GPL-3.0-or-later
 * Modifications : intégration à Mélo (paquet, réseau, adresses centralisées).
 */
package app.melo.potoken

class PoTokenException(message: String) : Exception(message)

// to be thrown if the WebView provided by the system is broken
class BadWebViewException(message: String) : Exception(message)

fun buildExceptionForJsError(error: String): Exception {
    return if (error.contains("SyntaxError")) {
        BadWebViewException(error)
    } else {
        PoTokenException(error)
    }
}
