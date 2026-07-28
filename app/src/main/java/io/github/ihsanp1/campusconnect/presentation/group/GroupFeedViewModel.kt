package io.github.ihsanp1.campusconnect.presentation.group

import android.util.Log
import androidx.lifecycle.ViewModel
import io.github.ihsanp1.campusconnect.data.model.Group
import io.github.ihsanp1.campusconnect.data.model.Post
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class GroupFeedViewModel : ViewModel() {

    private val firestore = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()

    private val listenerRegistrations = mutableListOf<ListenerRegistration>()

    /** Group currently being observed, so a repeat call does not attach a second pair. */
    private var observedGroupId: String? = null

    // Data Grup (Header)
    private val _groupInfo = MutableStateFlow<Group?>(null)
    val groupInfo: StateFlow<Group?> = _groupInfo

    // Data Postingan Grup
    private val _groupPosts = MutableStateFlow<List<Post>>(emptyList())
    val groupPosts: StateFlow<List<Post>> = _groupPosts

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    /**
     * Attaches the header and feed listeners for [groupId].
     *
     * The screen calls this from an effect, so it can run again for the same group.
     * Neither listener used to be tracked or removed, so every call left another pair
     * attached and writing into the same StateFlows.
     */
    fun loadGroupData(groupId: String) {
        if (groupId == observedGroupId) return
        detachListeners()
        observedGroupId = groupId
        _isLoading.value = true

        listenerRegistrations += firestore.collection("groups").document(groupId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Group header listener failed", error)
                    return@addSnapshotListener
                }
                if (snapshot != null) {
                    _groupInfo.value = snapshot.toObject(Group::class.java)
                }
            }

        listenerRegistrations += firestore.collection("posts")
            .whereEqualTo("groupId", groupId)
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Group feed listener failed", error)
                    _isLoading.value = false
                    return@addSnapshotListener
                }
                if (snapshot != null) {
                    _groupPosts.value = snapshot.toObjects(Post::class.java)
                }
                _isLoading.value = false
            }
    }

    private fun detachListeners() {
        listenerRegistrations.forEach { it.remove() }
        listenerRegistrations.clear()
    }


    fun deletePost(post: Post) {
        val userId = auth.currentUser?.uid ?: return
        if (post.authorId == userId) {
            firestore.collection("posts").document(post.postId).delete()
        }
    }

    fun updatePost(post: Post, newText: String) {
        val userId = auth.currentUser?.uid ?: return
        if (post.authorId == userId) {
            firestore.collection("posts").document(post.postId).update("text", newText)
        }
    }

    override fun onCleared() {
        detachListeners()
        observedGroupId = null
        super.onCleared()
    }

    private companion object {
        const val TAG = "GroupFeedViewModel"
    }
}