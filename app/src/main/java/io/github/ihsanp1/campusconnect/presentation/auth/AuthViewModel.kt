package io.github.ihsanp1.campusconnect.presentation.auth

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.ihsanp1.campusconnect.data.model.User
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

enum class AuthState { IDLE, LOADING, SUCCESS, ERROR }

data class AuthResult(
    val state: AuthState,
    val message: String? = null
)

class AuthViewModel : ViewModel() {

    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
    private val firestore = FirebaseFirestore.getInstance()

    private val _authResult = MutableStateFlow(AuthResult(AuthState.IDLE))
    val authResult: StateFlow<AuthResult> = _authResult.asStateFlow()

    /**
     * Creates the Auth account and its matching `users/{uid}` profile document.
     *
     * The two writes have to succeed together. If the profile write fails on its own
     * the account is left signed in with nothing to read, and the app dead-ends on
     * "Profile tidak ditemukan" with no way to recover, so a failure here deletes the
     * account it just created.
     */
    fun registerUser(
        email: String,
        pass: String,
        fullName: String,
        universityId: String,
        nim: String
    ) {
        val cleanEmail = email.trim()
        val cleanPass = pass.trim()
        val cleanName = fullName.trim()
        val cleanUniId = universityId.trim()
        val cleanNim = nim.trim()

        // Validate before touching the network: previously every mistake, down to an
        // empty field, cost a round trip and came back as a raw Firebase message.
        validateRegistration(cleanEmail, cleanPass, cleanName, cleanUniId, cleanNim)?.let { error ->
            _authResult.value = AuthResult(AuthState.ERROR, error)
            return
        }

        viewModelScope.launch {
            _authResult.value = AuthResult(AuthState.LOADING)

            var createdAccount: FirebaseUser? = null
            try {
                createdAccount = auth.createUserWithEmailAndPassword(cleanEmail, cleanPass)
                    .await().user
                    ?: throw IllegalStateException("Auth returned no user")

                val isVerified = isOnStudentRoster(cleanUniId, cleanNim)

                val profile = User(
                    uid = createdAccount.uid,
                    email = cleanEmail,
                    fullName = cleanName,
                    universityId = cleanUniId,
                    nim = cleanNim,
                    // Security rules re-check this against allowed_nims and reject the
                    // write if it disagrees, so a tampered client cannot self-verify.
                    verified = isVerified
                )

                firestore.collection("users").document(createdAccount.uid).set(profile).await()

                val status = if (isVerified) "Verified Student" else "Unverified User"
                _authResult.value = AuthResult(AuthState.SUCCESS, "Registration Successful! ($status)")
            } catch (e: Exception) {
                Log.e(TAG, "Registration failed", e)
                rollBack(createdAccount)
                _authResult.value = AuthResult(AuthState.ERROR, describe(e))
            }
        }
    }

    fun loginUser(email: String, pass: String) {
        val cleanEmail = email.trim()
        val cleanPass = pass.trim()

        if (cleanEmail.isEmpty() || cleanPass.isEmpty()) {
            _authResult.value = AuthResult(AuthState.ERROR, "Email dan password wajib diisi")
            return
        }

        viewModelScope.launch {
            _authResult.value = AuthResult(AuthState.LOADING)
            try {
                auth.signInWithEmailAndPassword(cleanEmail, cleanPass).await()
                _authResult.value = AuthResult(AuthState.SUCCESS, "Login Successful!")
            } catch (e: Exception) {
                _authResult.value = AuthResult(AuthState.ERROR, describe(e))
            }
        }
    }

    fun resetPassword(email: String) {
        val cleanEmail = email.trim()

        if (!isPlausibleEmail(cleanEmail)) {
            _authResult.value = AuthResult(AuthState.ERROR, "Masukkan alamat email yang valid")
            return
        }

        viewModelScope.launch {
            _authResult.value = AuthResult(AuthState.LOADING)
            try {
                auth.sendPasswordResetEmail(cleanEmail).await()
                _authResult.value = AuthResult(AuthState.SUCCESS, "Reset link sent to $cleanEmail")
            } catch (e: Exception) {
                _authResult.value = AuthResult(AuthState.ERROR, describe(e))
            }
        }
    }

    fun resetState() {
        _authResult.value = AuthResult(AuthState.IDLE)
    }

    /**
     * Looks the student number up by document ID rather than with a query.
     *
     * Security rules allow `get` on allowed_nims but deny `list`, so that nobody can
     * enumerate the roster — and a `whereEqualTo` query counts as a list and would be
     * rejected. This is why roster documents must be seeded with the ID
     * "{universityId}_{nim}".
     */
    private suspend fun isOnStudentRoster(universityId: String, nim: String): Boolean =
        firestore.collection("allowed_nims")
            .document("${universityId}_$nim")
            .get()
            .await()
            .exists()

    private suspend fun rollBack(account: FirebaseUser?) {
        if (account == null) return
        try {
            account.delete().await()
            Log.w(TAG, "Rolled back the orphaned auth account")
        } catch (e: Exception) {
            // Nothing more we can do from here; sign out so the app does not sit in a
            // half-registered state with a session but no profile.
            Log.e(TAG, "Could not roll back the auth account", e)
            auth.signOut()
        }
    }

    private fun validateRegistration(
        email: String,
        pass: String,
        fullName: String,
        universityId: String,
        nim: String
    ): String? = when {
        fullName.isEmpty() -> "Nama lengkap wajib diisi"
        !isPlausibleEmail(email) -> "Format email tidak valid"
        pass.length < MIN_PASSWORD_LENGTH -> "Password minimal $MIN_PASSWORD_LENGTH karakter"
        universityId.isEmpty() -> "Pilih kampus dari daftar yang tersedia"
        nim.isEmpty() -> "NIM wajib diisi"
        else -> null
    }

    /**
     * Deliberately a plain regex rather than [android.util.Patterns], so this stays a
     * pure function that unit tests can call without an Android runtime.
     */
    private fun isPlausibleEmail(email: String): Boolean = EMAIL_PATTERN.matches(email)

    /** Firebase's own messages are English and internal; map the common ones. */
    private fun describe(e: Exception): String = when (e) {
        is FirebaseAuthUserCollisionException -> "Email ini sudah terdaftar"
        is FirebaseAuthWeakPasswordException -> "Password terlalu lemah"
        is FirebaseAuthInvalidUserException -> "Akun tidak ditemukan"
        is FirebaseAuthInvalidCredentialsException -> "Email atau password salah"
        else -> e.message ?: "Terjadi kesalahan, coba lagi"
    }

    private companion object {
        const val TAG = "AuthViewModel"

        /** Firebase Authentication's own floor; rejecting earlier saves a round trip. */
        const val MIN_PASSWORD_LENGTH = 6

        val EMAIL_PATTERN = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]{2,}$")
    }
}
