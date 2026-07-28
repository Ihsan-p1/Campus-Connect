package io.github.ihsanp1.campusconnect.presentation.group

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.ihsanp1.campusconnect.data.model.Group
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

class GroupViewModel : ViewModel() {

    private val firestore = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()

    // Daftar Grup
    private val _groups = MutableStateFlow<List<Group>>(emptyList())
    val groups: StateFlow<List<Group>> = _groups

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    /** True when viewing a campus other than the user's own, which is read-only. */
    private val _isGuest = MutableStateFlow(false)
    val isGuest: StateFlow<Boolean> = _isGuest

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    fun clearError() {
        _errorMessage.value = null
    }

    private val listenerRegistrations = mutableListOf<ListenerRegistration>()

    /** Campus currently observed, so a repeat call does not attach a second listener. */
    private var observedUniversityId: String? = null

    /**
     * Loads the groups of [targetUniversityId], which is not necessarily the user's own
     * campus — browsing another campus is allowed, but read-only, hence [isGuest].
     *
     * Guarded and tracked: the screen calls this from an effect, and the listener was
     * previously created on every call and never removed.
     */
    fun loadGroups(targetUniversityId: String) {
        val userId = auth.currentUser?.uid ?: return
        if (targetUniversityId.isBlank() || targetUniversityId == observedUniversityId) return

        detachListeners()
        observedUniversityId = targetUniversityId
        _isLoading.value = true

        viewModelScope.launch {
            try {
                val myUni = firestore.collection("users").document(userId).get().await()
                    .getString("universityId") ?: ""
                _isGuest.value = targetUniversityId != myUni

                listenerRegistrations += firestore.collection("groups")
                    .whereEqualTo("universityId", targetUniversityId)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null) {
                            Log.e(TAG, "Error loading groups", error)
                            _isLoading.value = false
                            return@addSnapshotListener
                        }
                        if (snapshot != null) {
                            _groups.value = snapshot.toObjects(Group::class.java)
                        }
                        _isLoading.value = false
                    }
            } catch (e: Exception) {
                Log.e(TAG, "Could not resolve the user's campus", e)
                // Reset so a retry is possible rather than being blocked by the guard.
                observedUniversityId = null
                _isLoading.value = false
            }
        }
    }

    private fun detachListeners() {
        listenerRegistrations.forEach { it.remove() }
        listenerRegistrations.clear()
    }

    fun createGroup(name: String, description: String) {
        val userId = auth.currentUser?.uid ?: return

        viewModelScope.launch {
            try {
                val userDoc = firestore.collection("users").document(userId).get().await()
                val myUni = userDoc.getString("universityId") ?: return@launch

                // Security rules enforce this too; checking here avoids a write that
                // would only bounce back as a permission error.
                if (userDoc.getBoolean("verified") != true) {
                    _errorMessage.value = "Hanya mahasiswa terverifikasi yang bisa membuat grup"
                    return@launch
                }

                val newGroup = Group(
                    name = name,
                    description = description,
                    universityId = myUni,
                    creatorId = userId,
                    members = listOf(userId),
                    memberCount = 1
                )
                firestore.collection("groups").add(newGroup).await()
            } catch (e: Exception) {
                // Rethrowing from inside viewModelScope does not reach the UI, it
                // crashes the app. Report through state instead.
                Log.e(TAG, "Error creating group", e)
                _errorMessage.value = "Gagal membuat grup"
            }
        }
    }

    fun joinGroup(groupId: String) {
        val userId = auth.currentUser?.uid ?: return

        // Both fields in one write. As two separate updates the first one changes only
        // `members`, and the security rule requires membership and the counter to move
        // together, so the write would be rejected.
        firestore.collection("groups").document(groupId).update(
            mapOf(
                "members" to FieldValue.arrayUnion(userId),
                "memberCount" to FieldValue.increment(1)
            )
        ).addOnFailureListener { e ->
            Log.e(TAG, "Could not join group", e)
            _errorMessage.value = "Gagal bergabung ke grup"
        }
    }

    override fun onCleared() {
        detachListeners()
        observedUniversityId = null
        super.onCleared()
    }

    private companion object {
        const val TAG = "GroupViewModel"
    }
}