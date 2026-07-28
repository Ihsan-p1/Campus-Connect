package io.github.ihsanp1.campusconnect.presentation.profile

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.ihsanp1.campusconnect.data.model.Post
import io.github.ihsanp1.campusconnect.data.model.User
import io.github.ihsanp1.campusconnect.data.remote.CloudinaryUploader
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

class ProfileViewModel(application: Application) : AndroidViewModel(application) {

    private val firestore = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()

    // Track all listener registrations for cleanup
    private val listenerRegistrations = mutableListOf<ListenerRegistration>()

    private val _userProfile = MutableStateFlow<User?>(null)
    val userProfile: StateFlow<User?> = _userProfile

    private val _myPosts = MutableStateFlow<List<Post>>(emptyList())
    val myPosts: StateFlow<List<Post>> = _myPosts.asStateFlow()

    private val _savedPosts = MutableStateFlow<List<Post>>(emptyList())
    val savedPosts: StateFlow<List<Post>> = _savedPosts.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    init {
        loadUserProfileAndSavedPosts()
        loadMyPosts()
    }

    fun loadUserProfileAndSavedPosts() {
        val userId = auth.currentUser?.uid
        
        if (userId == null) {
            _userProfile.value = null
            _savedPosts.value = emptyList()
            _isLoading.value = false
            return
        }
        
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val userListener = firestore.collection("users").document(userId)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null) {
                            _errorMessage.value = "Gagal memuat profil: ${error.message}"
                            Log.e(TAG, "Error loading profile", error)
                            _isLoading.value = false
                            return@addSnapshotListener
                        }
                        
                        if (snapshot != null && snapshot.exists()) {
                            val user = snapshot.toObject(User::class.java)
                            _userProfile.value = user

                            val savedIds = user?.savedPostIds?.filter { it.isNotBlank() } ?: emptyList()
                            if (savedIds.isNotEmpty()) {
                                fetchSavedPosts(savedIds)
                            } else {
                                _savedPosts.value = emptyList()
                            }
                            _isLoading.value = false
                        } else {
                            // Registration always writes this document, so a miss means
                            // the account is in a broken state the user cannot fix in-app.
                            Log.e(TAG, "User document not found for $userId!")
                            _errorMessage.value = "Profile tidak ditemukan. Silahkan logout dan login kembali."
                            _isLoading.value = false
                        }
                    }
                listenerRegistrations.add(userListener)
            } catch (e: Exception) {
                _errorMessage.value = "Terjadi kesalahan saat memuat profil"
                Log.e(TAG, "Error loading profile", e)
                _isLoading.value = false
            }
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }

    fun loadMyPosts() {
        val userId = auth.currentUser?.uid ?: return
        viewModelScope.launch {
            try {
                val myPostsListener = firestore.collection("posts")
                    .whereEqualTo("authorId", userId)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null) {
                            Log.e(TAG, "Error loading my posts", error)
                            return@addSnapshotListener
                        }
                        if (snapshot != null) {
                            val posts = snapshot.toObjects(Post::class.java)
                            _myPosts.value = posts
                        }
                    }
                listenerRegistrations.add(myPostsListener)
            } catch (e: Exception) {
                Log.e(TAG, "Error loading my posts", e)
            }
        }
    }

    private fun fetchSavedPosts(postIds: List<String>) {
        viewModelScope.launch {
            try {
                // Fetching one document at a time cost one sequential round trip per
                // bookmark. whereIn takes up to ten ids at once, and the chunks can run
                // concurrently, so 20 bookmarks go from 20 round trips to 2.
                val posts = coroutineScope {
                    postIds.chunked(FIRESTORE_IN_LIMIT)
                        .map { chunk ->
                            async {
                                firestore.collection("posts")
                                    .whereIn(FieldPath.documentId(), chunk)
                                    .get()
                                    .await()
                                    .toObjects(Post::class.java)
                            }
                        }
                        .awaitAll()
                        .flatten()
                }

                // whereIn returns documents in arbitrary order, so restore the order the
                // ids were saved in. Deleted posts simply drop out.
                val postsById = posts.associateBy { it.postId }
                _savedPosts.value = postIds.mapNotNull(postsById::get)
            } catch (e: Exception) {
                Log.e(TAG, "Could not load saved posts", e)
                _savedPosts.value = emptyList()
            }
        }
    }

    fun updateProfileData(bio: String, major: String, instagram: String, github: String) {
        val userId = auth.currentUser?.uid ?: return
        viewModelScope.launch {
            try {
                val updates = hashMapOf<String, Any>(
                    "bio" to bio,
                    "major" to major,
                    "instagram" to instagram,
                    "github" to github
                )
                firestore.collection("users").document(userId).update(updates).await()
            } catch (e: Exception) {
                Log.e(TAG, "Error updating profile", e)
                _errorMessage.value = "Gagal mengupdate profil"
            }
        }
    }

    fun updateProfilePicture(imageUri: Uri) {
        val userId = auth.currentUser?.uid ?: return
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val uploadedUrl = CloudinaryUploader.upload(
                    context = getApplication(),
                    imageUri = imageUri,
                    folder = CloudinaryUploader.FOLDER_AVATARS
                )

                if (uploadedUrl == null) {
                    _errorMessage.value = "Gagal mengupload foto profil"
                    return@launch
                }

                // The profile snapshot listener picks the new URL up on its own.
                firestore.collection("users").document(userId)
                    .update("profilePictureUrl", uploadedUrl)
                    .await()
            } catch (e: Exception) {
                Log.e(TAG, "Could not update profile picture", e)
                _errorMessage.value = "Gagal mengupload foto profil"
            } finally {
                _isLoading.value = false
            }
        }
    }

    override fun onCleared() {
        listenerRegistrations.forEach { it.remove() }
        listenerRegistrations.clear()
        
        // Clearing state matters because a new sign-in reuses the process.
        _userProfile.value = null
        _myPosts.value = emptyList()
        _savedPosts.value = emptyList()
        
        super.onCleared()
    }

    fun toggleLike(post: Post) {
        val userId = auth.currentUser?.uid ?: return
        
        // Optimistic update
        val isLiked = post.likedBy.contains(userId)
        val newLikeCount = if (isLiked) post.voteCount - 1 else post.voteCount + 1
        val newLikedBy = if (isLiked) post.likedBy - userId else post.likedBy + userId
        val updatedPost = post.copy(voteCount = newLikeCount, likedBy = newLikedBy)

        // Update in myPosts
        _myPosts.value = _myPosts.value.map { if (it.postId == post.postId) updatedPost else it }
        // Update in savedPosts
        _savedPosts.value = _savedPosts.value.map { if (it.postId == post.postId) updatedPost else it }

        // Network request
        val postRef = firestore.collection("posts").document(post.postId)
        firestore.runTransaction { transaction ->
            val snapshot = transaction.get(postRef)
            if (!snapshot.exists()) {
                throw IllegalStateException("Post no longer exists")
            }
            val currentLikes = snapshot.getLong("voteCount") ?: 0
            @Suppress("UNCHECKED_CAST")
            val likedBy = snapshot.get("likedBy") as? List<String> ?: emptyList()

            if (likedBy.contains(userId)) {
                transaction.update(postRef, "voteCount", currentLikes - 1)
                transaction.update(postRef, "likedBy", likedBy - userId)
            } else {
                transaction.update(postRef, "voteCount", currentLikes + 1)
                transaction.update(postRef, "likedBy", likedBy + userId)
            }
        }.addOnFailureListener {
            // Revert on failure
            _myPosts.value = _myPosts.value.map { if (it.postId == post.postId) post else it }
            _savedPosts.value = _savedPosts.value.map { if (it.postId == post.postId) post else it }
        }
    }

    fun toggleBookmark(post: Post) {
        val userId = auth.currentUser?.uid ?: return
        val userRef = firestore.collection("users").document(userId)
        val currentSaved = _userProfile.value?.savedPostIds ?: emptyList()

        if (currentSaved.contains(post.postId)) {
            userRef.update("savedPostIds", FieldValue.arrayRemove(post.postId))
        } else {
            userRef.update("savedPostIds", FieldValue.arrayUnion(post.postId))
        }
    }

    private companion object {
        const val TAG = "ProfileViewModel"

        /** Firestore rejects a whereIn clause with more than ten values. */
        const val FIRESTORE_IN_LIMIT = 10
    }
}
