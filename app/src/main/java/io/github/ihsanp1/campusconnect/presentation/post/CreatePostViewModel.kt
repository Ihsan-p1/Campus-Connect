package io.github.ihsanp1.campusconnect.presentation.post

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.ihsanp1.campusconnect.data.model.Post
import io.github.ihsanp1.campusconnect.data.remote.CloudinaryUploader
import io.github.ihsanp1.campusconnect.ml.TextClassifier
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.Date

sealed interface PostState {
    object Idle : PostState
    object Loading : PostState
    object Success : PostState
    data class Error(val message: String) : PostState
}

class CreatePostViewModel(application: Application) : AndroidViewModel(application) {

    private val firestore = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()

    private val _postState = MutableStateFlow<PostState>(PostState.Idle)
    val postState: StateFlow<PostState> = _postState

    fun createPost(
        title: String,
        text: String,
        imageUri: Uri?,
        category: String,
        groupId: String? = null,
        tags: List<String> = emptyList()
    ) {
        viewModelScope.launch {
            _postState.value = PostState.Loading
            try {
                // Screen before spending a network round trip. The title was not
                // checked before, so an insult in the headline went straight through.
                val classification = TextClassifier.classify("$title $text")
                if (classification.isToxic) {
                    Log.w(TAG, "Rejected post, toxicity margin ${classification.confidence}")
                    throw SecurityException("Post rejected: Toxic content detected.")
                }

                val user = auth.currentUser ?: throw IllegalStateException("User not logged in!")
                val userDoc = firestore.collection("users").document(user.uid).get().await()
                val authorName = userDoc.getString("fullName") ?: "Anonymous"
                val universityId = userDoc.getString("universityId") ?: "Unknown"
                val authorAvatarUrl = userDoc.getString("profilePictureUrl") ?: ""
                val isAuthorVerified = userDoc.getBoolean("verified") ?: false
                if (!isAuthorVerified) throw IllegalStateException("Account not verified.")

                // PostCard renders its group badge from groupName, which nothing ever
                // populated, so posts made inside a group never showed one. Denormalise
                // it at write time rather than joining on every render.
                val groupName = groupId?.let { id ->
                    firestore.collection("groups").document(id).get().await().getString("name")
                }

                // A failed upload must not silently drop the image, so treat it as fatal.
                val imageUrl = imageUri?.let { uri ->
                    CloudinaryUploader.upload(
                        context = getApplication(),
                        imageUri = uri,
                        folder = CloudinaryUploader.FOLDER_POSTS
                    ) ?: throw IllegalStateException("Image upload failed.")
                }

                val newPost = Post(
                    authorId = user.uid,
                    authorName = authorName,
                    authorAvatarUrl = authorAvatarUrl,
                    authorVerified = isAuthorVerified,
                    universityId = universityId,
                    title = title,
                    text = text,
                    imageUrl = imageUrl,
                    category = category,
                    timestamp = Date(),
                    createdAt = System.currentTimeMillis(),
                    voteCount = 0,
                    commentCount = 0,
                    likedBy = emptyList(),
                    groupId = groupId,
                    groupName = groupName,
                    tags = tags
                )

                firestore.collection("posts").add(newPost).await()
                _postState.value = PostState.Success
            } catch (e: SecurityException) {
                _postState.value = PostState.Error(e.message ?: "Content contains toxic words.")
            } catch (e: Exception) {
                Log.e(TAG, "Could not create post", e)
                _postState.value = PostState.Error(e.message ?: "Failed to create post.")
            }
        }
    }

    fun resetState() {
        _postState.value = PostState.Idle
    }

    private companion object {
        const val TAG = "CreatePostViewModel"
    }
}