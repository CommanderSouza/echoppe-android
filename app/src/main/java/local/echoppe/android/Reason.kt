package local.echoppe.android

import android.text.format.DateFormat
import local.echoppe.core.Refusal
import java.io.IOException
import java.util.Date

/** What to tell when something failed. */
fun reason(e: Throwable): String = when (e) {
    is HttpException -> when {
        e.until != null -> "GitHub answers no more questions until ${time(e.until)}. A token of your own, in the settings, raises that limit."
        e.status == 401 || e.status == 403 -> "The server does not let the store in (${e.status})"
        e.status == 404 || e.status == 410 -> "It is no longer there (${e.status})"
        else -> "The server answered with an error (${e.status})"
    }
    is WrongFileException -> "The file is not the one that was announced, so it was thrown away"
    is SignedJar.BadSignatureException -> "The repository is not signed by its owner, so nothing was taken over"
    is Repositories.NoRepositoryException -> "There is no F-Droid repository at this address"
    is Links.NoAppException -> if (e.handedOn) "This site hands out other people's apps, and nobody can tell what was changed in them. Follow the project itself instead." else "The store cannot follow this address"
    is PlayRefusedException -> if (e.paid) "It costs money. The store has no account to buy it with." else "Play does not offer it for this phone or country"
    is RefusedException -> when (e.refusal) {
        Refusal.NoApp -> "The file is no app that Android can read"
        Refusal.OtherApp -> "The file is another app than the one on the phone"
        Refusal.OtherSigner -> "It is signed by someone else than the app on the phone. To change over, uninstall that one first; what it keeps goes with it."
        Refusal.NotAnnounced -> "The file is not signed as its source announced, so it was thrown away"
        Refusal.Older -> "The version on the phone is newer"
    }
    is InstallException -> installer(e.message.orEmpty())
    is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException, is java.net.NoRouteToHostException -> "The server cannot be reached"
    is javax.net.ssl.SSLException -> "The connection is not secure, so the store did not use it"
    is IOException -> "The connection was cut"
    else -> e.message ?: e.javaClass.simpleName
}

private fun time(at: Long) = DateFormat.format("HH:mm", Date(at)).toString()

/** Android's answers are for programmers. */
private fun installer(answer: String): String = when {
    "INSUFFICIENT_STORAGE" in answer -> "There is not enough space on the phone"
    "UPDATE_INCOMPATIBLE" in answer || "SHARED_USER_INCOMPATIBLE" in answer -> reason(RefusedException(Refusal.OtherSigner))
    "VERSION_DOWNGRADE" in answer -> reason(RefusedException(Refusal.Older))
    "NO_MATCHING_ABIS" in answer || "MISSING_SPLIT" in answer -> "This version is not for the processor of this phone"
    "OLDER_SDK" in answer -> "It needs a newer Android"
    "DEPRECATED_SDK_VERSION" in answer -> "It was made for such an old Android that this one refuses it"
    "MISSING_SHARED_LIBRARY" in answer -> "It needs a shared library that is not on this phone"
    answer.isEmpty() -> "Android did not install it"
    else -> answer
}
