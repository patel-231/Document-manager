package com.example.firebase

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.example.R
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

private const val TAG = "GoogleAuthHelper"

tailrec fun Context?.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Google Sign-In via Jetpack Credential Manager.
 * DocVault remains local-first offline; this is triggered only when the user opts into
 * Cloud Database sync or Dataset contribution.
 */
object GoogleAuthHelper {

    fun currentUser(): FirebaseUser? = runCatching { Firebase.auth.currentUser }.getOrNull()

    private fun resolveWebClientId(context: Context): String? {
        return try {
            context.getString(R.string.default_web_client_id).trim().ifBlank { null }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read R.string.default_web_client_id", e)
            null
        }
    }

    suspend fun attemptAutoSignIn(context: Context): FirebaseUser? {
        val existing = currentUser()
        if (existing != null) return existing
        val webClientId = resolveWebClientId(context) ?: return null
        val activity = context.findActivity() ?: return null
        return try {
            val credentialManager = CredentialManager.create(context)
            val option = GetGoogleIdOption.Builder()
                .setServerClientId(webClientId)
                .setFilterByAuthorizedAccounts(true)
                .setAutoSelectEnabled(true)
                .build()
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(option)
                .build()
            val response = credentialManager.getCredential(activity, request)
            handleCredentialResponse(response).getOrNull()
        } catch (e: CancellationException) {
            throw e
        } catch (_: NoCredentialException) {
            null
        } catch (e: Exception) {
            Log.d(TAG, "Auto sign-in unavailable: ${e.message}")
            null
        }
    }

    suspend fun signInInteractive(context: Context): Result<FirebaseUser> {
        val webClientId = resolveWebClientId(context)
            ?: return Result.failure(
                IllegalStateException("Google Sign-In is not configured (missing default_web_client_id).")
            )
        val activity = context.findActivity()
            ?: return Result.failure(
                IllegalStateException("Unable to open sign-in from this screen context.")
            )
        return try {
            val credentialManager = CredentialManager.create(context)
            val option = GetSignInWithGoogleOption.Builder(webClientId).build()
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(option)
                .build()
            val response = credentialManager.getCredential(activity, request)
            handleCredentialResponse(response)
        } catch (e: GetCredentialCancellationException) {
            Log.w(TAG, "Google Sign-In cancelled or dismissed: ${e.message}", e)
            Result.failure(Exception("Sign-in cancelled."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: NoCredentialException) {
            Result.failure(Exception("No Google account found on this device. Add one in Android Settings."))
        } catch (e: Exception) {
            Log.w(TAG, "Google sign-in failed", e)
            Result.failure(e)
        }
    }

    private suspend fun handleCredentialResponse(response: GetCredentialResponse): Result<FirebaseUser> {
        val credential = response.credential
        if (credential is CustomCredential &&
            credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
        ) {
            return try {
                val googleIdTokenCredential = GoogleIdTokenCredential.createFrom(credential.data)
                val firebaseCredential = GoogleAuthProvider.getCredential(googleIdTokenCredential.idToken, null)
                val authResult = Firebase.auth.signInWithCredential(firebaseCredential).await()
                val user = authResult.user
                    ?: return Result.failure(IllegalStateException("Firebase returned no authenticated user."))
                Result.success(user)
            } catch (e: GoogleIdTokenParsingException) {
                Result.failure(e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
        return Result.failure(IllegalStateException("Unsupported credential type returned."))
    }

    suspend fun signOut(context: Context): Result<Unit> = withContext(NonCancellable) {
        runCatching {
            Firebase.auth.signOut()
            val credentialManager = CredentialManager.create(context.applicationContext)
            runCatching { credentialManager.clearCredentialState(ClearCredentialStateRequest()) }
            Unit
        }
    }
}
