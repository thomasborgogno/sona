package com.bortho.sona.sync

import android.app.Activity
import com.google.firebase.FirebaseException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** The signed-in account (Firebase user, phone sign-in). */
data class Account(val uid: String, val name: String?, val phone: String?)

sealed interface SignInResult {
    data object Success : SignInResult
    data object Cancelled : SignInResult
    data class Failed(val message: String) : SignInResult
}

/** Outcome of asking Firebase to send the SMS code. */
sealed interface CodeRequest {
    /** The SMS was sent: the user types the code, then [AccountRepository.verifyCode]. */
    data class Sent(val verificationId: String, val resendToken: PhoneAuthProvider.ForceResendingToken) : CodeRequest
    /** Android read the SMS (or verified the number instantly) and the user is already signed in. */
    data object SignedIn : CodeRequest
    data class Failed(val message: String) : CodeRequest
}

/**
 * Optional phone-number sign-in (Firebase Auth, SMS code). Without an account the app works fully offline;
 * signing in enables the cloud sync.
 */
@Singleton
class AccountRepository @Inject constructor(private val auth: FirebaseAuth) {
    private val _account = MutableStateFlow(auth.currentUser?.toAccount())
    val account: StateFlow<Account?> = _account.asStateFlow()

    init {
        auth.setLanguageCode("it")
        // Sóna is sideloaded (GitHub releases), never installed from the Play Store: Play Integrity can't recognise
        // it and Firebase rejects the token ("Invalid app info in play_integrity_token"). Use the reCAPTCHA check
        // instead (a browser page shown once per sign-in) — despite the name, this is supported outside tests.
        auth.firebaseAuthSettings.forceRecaptchaFlowForTesting(true)
        auth.addAuthStateListener { _account.value = it.currentUser?.toAccount() }
    }

    val uid: String? get() = auth.currentUser?.uid

    /**
     * Sends the SMS code to [phoneE164] (e.g. +393331234567). Needs the Activity: Firebase shows a reCAPTCHA page
     * over it before sending the SMS.
     * Pass [resend] to send a new code for the same number.
     */
    suspend fun requestCode(activity: Activity, phoneE164: String, resend: PhoneAuthProvider.ForceResendingToken? = null): CodeRequest =
        suspendCancellableCoroutine { cont ->
            val callbacks = object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
                override fun onVerificationCompleted(credential: PhoneAuthCredential) {
                    // Instant verification or SMS auto-retrieval: sign in straight away.
                    auth.signInWithCredential(credential)
                        .addOnSuccessListener { if (cont.isActive) cont.resume(CodeRequest.SignedIn) }
                        .addOnFailureListener { if (cont.isActive) cont.resume(CodeRequest.Failed(message(it))) }
                }

                override fun onVerificationFailed(e: FirebaseException) {
                    if (cont.isActive) cont.resume(CodeRequest.Failed(message(e)))
                }

                override fun onCodeSent(verificationId: String, token: PhoneAuthProvider.ForceResendingToken) {
                    if (cont.isActive) cont.resume(CodeRequest.Sent(verificationId, token))
                }
            }
            val options = PhoneAuthOptions.newBuilder(auth)
                .setPhoneNumber(phoneE164)
                .setTimeout(60L, TimeUnit.SECONDS)
                .setActivity(activity)
                .setCallbacks(callbacks)
                .apply { if (resend != null) setForceResendingToken(resend) }
                .build()
            PhoneAuthProvider.verifyPhoneNumber(options)
        }

    /** Signs in with the code the user typed. */
    suspend fun verifyCode(verificationId: String, code: String): SignInResult = try {
        auth.signInWithCredential(PhoneAuthProvider.getCredential(verificationId, code.trim())).await()
        SignInResult.Success
    } catch (e: Exception) {
        SignInResult.Failed(message(e))
    }

    /** Signs out of Firebase; local data stays. */
    fun signOut() = auth.signOut()

    private fun message(e: Exception): String = when (e) {
        is FirebaseAuthInvalidCredentialsException ->
            if (e.errorCode == "ERROR_INVALID_VERIFICATION_CODE") "Codice non valido" else "Numero di telefono non valido"
        is FirebaseTooManyRequestsException -> "Troppi tentativi: riprova più tardi"
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun FirebaseUser.toAccount() = Account(uid, displayName, phoneNumber)

    companion object {
        /**
         * Normalises what the user typed to E.164: spaces/dashes removed, "00" → "+", and a bare Italian number
         * (no prefix) gets +39. Returns null when it can't be a phone number.
         */
        fun normalizePhone(input: String): String? {
            var s = input.filter { it.isDigit() || it == '+' }
            if (s.startsWith("00")) s = "+" + s.drop(2)
            if (!s.startsWith("+")) s = "+39$s"
            if (s.count { it == '+' } != 1) return null
            val digits = s.drop(1)
            return if (digits.length in 8..15 && digits.all(Char::isDigit)) s else null
        }
    }
}
