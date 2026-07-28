package io.github.ihsanp1.campusconnect.presentation.post

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.ihsanp1.campusconnect.data.model.Comment
import io.github.ihsanp1.campusconnect.data.model.Post
import io.github.ihsanp1.campusconnect.data.model.User
import io.github.ihsanp1.campusconnect.ml.TextClassifier
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.Date

class PostDetailViewModel : ViewModel() {
    private val firestore = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()

    private val listenerRegistrations = mutableListOf<ListenerRegistration>()

    private val _selectedPost = MutableStateFlow<Post?>(null)
    val selectedPost: StateFlow<Post?> = _selectedPost.asStateFlow()

    private val _comments = MutableStateFlow<List<Comment>>(emptyList())
    val comments: StateFlow<List<Comment>> = _comments.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    /** Surfaces moderation and write failures that were previously only logged. */
    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    fun clearError() {
        _errorMessage.value = null
    }

    fun loadPost(postId: String) {
        viewModelScope.launch {
            _isLoading.value = true
            val postListener = firestore.collection("posts").document(postId)
                .addSnapshotListener { snapshot, e ->
                    if (e != null) {
                        Log.e(TAG, "Listen failed.", e)
                        return@addSnapshotListener
                    }
                    if (snapshot != null && snapshot.exists()) {
                        val post = snapshot.toObject(Post::class.java)
                        _selectedPost.value = post
                    }
                }
            listenerRegistrations.add(postListener)
            
            loadComments(postId)
            
            _isLoading.value = false
        }
    }

    private fun loadComments(postId: String) {
        val commentsListener = firestore.collection("posts").document(postId)
            .collection("comments")
            .orderBy("timestamp", Query.Direction.ASCENDING)
            .addSnapshotListener { snapshot, e ->
                if (e != null) return@addSnapshotListener
                if (snapshot != null) {
                    val commentsList = snapshot.toObjects(Comment::class.java)
                    _comments.value = commentsList
                }
            }
        listenerRegistrations.add(commentsListener)
    }

    fun sendComment(postId: String, text: String) {
        if (text.isBlank()) return

        viewModelScope.launch {
            val user = auth.currentUser ?: return@launch

            // Comments were not screened at all, so the moderation that blocked a
            // toxic post could be bypassed by writing the same words underneath it.
            if (TextClassifier.classify(text).isToxic) {
                _errorMessage.value = "Komentar ditolak: terdeteksi konten toxic."
                return@launch
            }

            val currentPost = _selectedPost.value
            if (currentPost != null) {
                _selectedPost.value = currentPost.copy(commentCount = currentPost.commentCount + 1)
            }

            val userDoc = firestore.collection("users").document(user.uid).get().await()
            val authorName = userDoc.toObject(User::class.java)?.fullName ?: "Anonymous"

            val commentRef = firestore.collection("posts").document(postId)
                .collection("comments").document()

            val comment = Comment(
                postId = postId,
                authorId = user.uid,
                authorName = authorName,
                text = text,
                timestamp = Date()
            )

            try {
                commentRef.set(comment).await()
                firestore.collection("posts").document(postId)
                    .update("commentCount", FieldValue.increment(1))
            } catch (e: Exception) {
                Log.e(TAG, "Could not send comment", e)
                if (currentPost != null) {
                    _selectedPost.value = currentPost
                }
                _errorMessage.value = "Gagal mengirim komentar."
            }
        }
    }

    fun toggleLike(post: Post) {
        val userId = auth.currentUser?.uid ?: return
        
        // Optimistic update so the tap feels instant; reverted below on failure.
        val isLiked = post.likedBy.contains(userId)
        val newLikeCount = if (isLiked) post.voteCount - 1 else post.voteCount + 1
        val newLikedBy = if (isLiked) post.likedBy - userId else post.likedBy + userId
        
        _selectedPost.value = post.copy(voteCount = newLikeCount, likedBy = newLikedBy)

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
            _selectedPost.value = post
        }
    }

    fun toggleLikeComment(postId: String, comment: Comment) {
        val userId = auth.currentUser?.uid ?: return
        
        // Optimistic update so the tap feels instant; reverted below on failure.
        val isLiked = comment.likedBy.contains(userId)
        val newLikeCount = if (isLiked) comment.voteCount - 1 else comment.voteCount + 1
        val newLikedBy = if (isLiked) comment.likedBy - userId else comment.likedBy + userId
        
        val updatedComment = comment.copy(voteCount = newLikeCount, likedBy = newLikedBy)
        _comments.value = _comments.value.map { if (it.id == comment.id) updatedComment else it }

        val commentRef = firestore.collection("posts").document(postId)
            .collection("comments").document(comment.id)

        firestore.runTransaction { transaction ->
            val snapshot = transaction.get(commentRef)
            
            if (!snapshot.exists()) {
                throw IllegalStateException("Comment no longer exists")
            }
            
            val currentLikes = snapshot.getLong("voteCount") ?: 0
            @Suppress("UNCHECKED_CAST")
            val likedBy = snapshot.get("likedBy") as? List<String> ?: emptyList()

            if (likedBy.contains(userId)) {
                transaction.update(commentRef, "voteCount", currentLikes - 1)
                transaction.update(commentRef, "likedBy", likedBy - userId)
            } else {
                transaction.update(commentRef, "voteCount", currentLikes + 1)
                transaction.update(commentRef, "likedBy", likedBy + userId)
            }
        }.addOnFailureListener {
            // Revert on failure
            _comments.value = _comments.value.map { if (it.id == comment.id) comment else it }
        }
    }

    /**
     * These four mutations had no ownership check at all, unlike the equivalents in
     * HomeViewModel and GroupFeedViewModel. Security rules are the real boundary, but
     * checking here too keeps the UI honest and avoids a pointless rejected write.
     */
    private fun ownsPost(): Boolean =
        _selectedPost.value?.authorId != null &&
            _selectedPost.value?.authorId == auth.currentUser?.uid

    private fun ownsComment(commentId: String): Boolean =
        _comments.value.firstOrNull { it.id == commentId }?.authorId == auth.currentUser?.uid

    fun deletePost(postId: String, onSuccess: () -> Unit) {
        if (!ownsPost()) return
        firestore.collection("posts").document(postId)
            .delete()
            .addOnSuccessListener { onSuccess() }
            .addOnFailureListener { e -> Log.e(TAG, "Could not delete post", e) }
    }

    fun editPost(postId: String, newText: String) {
        if (newText.isBlank() || !ownsPost()) return

        viewModelScope.launch {
            if (TextClassifier.classify(newText).isToxic) {
                _errorMessage.value = "Perubahan ditolak: terdeteksi konten toxic."
                return@launch
            }
            firestore.collection("posts").document(postId).update("text", newText)
        }
    }

    fun deleteComment(postId: String, commentId: String) {
        if (!ownsComment(commentId)) return
        val currentPost = _selectedPost.value
        if (currentPost != null && currentPost.commentCount > 0) {
            _selectedPost.value = currentPost.copy(commentCount = currentPost.commentCount - 1)
        }
        
        _comments.value = _comments.value.filter { it.id != commentId }
        
        firestore.collection("posts").document(postId)
            .collection("comments").document(commentId)
            .delete()
            .addOnSuccessListener {
                firestore.collection("posts").document(postId)
                    .update("commentCount", FieldValue.increment(-1))
            }
            .addOnFailureListener { e ->
                Log.e(TAG, "Failed to delete comment", e)
                if (currentPost != null) {
                    _selectedPost.value = currentPost
                }
                loadComments(postId)
            }
    }

    fun editComment(postId: String, commentId: String, newText: String) {
        if (newText.isBlank() || !ownsComment(commentId)) return

        viewModelScope.launch {
            if (TextClassifier.classify(newText).isToxic) {
                _errorMessage.value = "Perubahan ditolak: terdeteksi konten toxic."
                return@launch
            }
            firestore.collection("posts").document(postId)
                .collection("comments").document(commentId)
                .update("text", newText)
        }
    }

    override fun onCleared() {
        listenerRegistrations.forEach { it.remove() }
        listenerRegistrations.clear()
        super.onCleared()
    }

    private companion object {
        const val TAG = "PostDetailViewModel"
    }
}