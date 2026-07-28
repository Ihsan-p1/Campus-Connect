package io.github.ihsanp1.campusconnect.presentation.home

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.ihsanp1.campusconnect.data.model.Campuses
import io.github.ihsanp1.campusconnect.data.model.Group
import io.github.ihsanp1.campusconnect.data.model.Post
import io.github.ihsanp1.campusconnect.data.model.User
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

enum class SortType { POPULAR, NEWEST }

class HomeViewModel : ViewModel() {

    private val firestore = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()

    private val listenerRegistrations = mutableListOf<ListenerRegistration>()

    // Main Post List (Pagination supported)
    private val _posts = MutableStateFlow<List<Post>>(emptyList())
    val filteredPosts: StateFlow<List<Post>> = _posts.asStateFlow()

    // Pagination State
    private var lastVisibleDocument: DocumentSnapshot? = null
    private var isLastPage = false

    // State Search & Filter
    private val _searchText = MutableStateFlow("")
    val searchText: StateFlow<String> = _searchText.asStateFlow()

    private val _selectedCategoryFilter = MutableStateFlow(CATEGORY_ALL)
    val selectedCategoryFilter: StateFlow<String> = _selectedCategoryFilter.asStateFlow()

    private val _currentUserData = MutableStateFlow<User?>(null)
    val currentUserData: StateFlow<User?> = _currentUserData.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _currentViewUniversity = MutableStateFlow(UNIVERSITY_LOADING)
    val currentViewUniversity: StateFlow<String> = _currentViewUniversity.asStateFlow()

    private val _canPost = MutableStateFlow(false)
    val canPost: StateFlow<Boolean> = _canPost.asStateFlow()

    private val _currentSortType = MutableStateFlow(SortType.POPULAR)
    val currentSortType: StateFlow<SortType> = _currentSortType.asStateFlow()

    private var myUniversityId: String = ""

    /** Shared with the registration form so the two lists cannot drift apart again. */
    val availableUniversities = Campuses.IDS

    // --- Tag State ---
    private val _tags = MutableStateFlow(listOf("#BeasiswaLPDP", "#InfoMagang", "#UjianTengahSemester", "#CampusLife", "#EventCampus", "#KarirTech"))
    val tags: StateFlow<List<String>> = _tags.asStateFlow()

    private val _selectedTag = MutableStateFlow<String?>(null)
    val selectedTag: StateFlow<String?> = _selectedTag.asStateFlow()

    private val _isGeneratingTags = MutableStateFlow(false)
    val isGeneratingTags: StateFlow<Boolean> = _isGeneratingTags.asStateFlow()

    init {
        startListeningToUser()
    }

    // --- User & Campus Logic ---

    private fun startListeningToUser() {
        val userId = auth.currentUser?.uid ?: return
        
        val userListener = firestore.collection("users").document(userId)
            .addSnapshotListener { document, error ->
                if (error != null) {
                    Log.e(TAG, "User listener error", error)
                    return@addSnapshotListener
                }
                if (document != null && document.exists()) {
                    val user = document.toObject(User::class.java)
                    _currentUserData.value = user

                    if (myUniversityId.isEmpty()) {
                        myUniversityId = user?.universityId ?: ""
                        Log.d(TAG, "User university: $myUniversityId")
                        switchCampus(myUniversityId)
                    }
                } else {
                    // Registration always writes this document; a miss means the
                    // account is in a state the user cannot repair from inside the app.
                    Log.e(TAG, "User document not found for $userId!")
                }
            }
        listenerRegistrations.add(userListener)
    }

    fun switchCampus(targetUniversity: String) {
        _currentViewUniversity.value = targetUniversity
        _canPost.value = (targetUniversity == myUniversityId)
        loadPosts(reset = true)
    }

    fun onCategoryFilterChange(category: String) {
        _selectedCategoryFilter.value = category
        loadPosts(reset = true)
    }

    fun switchSortType(sortType: SortType) {
        _currentSortType.value = sortType
        loadPosts(reset = true)
    }

    fun onSearchTextChange(text: String) {
        _searchText.value = text
        loadPosts(reset = true)
    }

    fun onTagSelected(tag: String?) {
        _selectedTag.value = tag
        loadPosts(reset = true)
    }

    fun generateTrendingTags(category: String) {
        viewModelScope.launch {
            _isGeneratingTags.value = true
            // Mock AI Generation delay
            kotlinx.coroutines.delay(1500)
            
            val newTags = when (category) {
                "Academic" -> listOf("#UjianTengahSemester", "#Skripsi", "#KRS", "#Beasiswa", "#StudyGroup")
                "News" -> listOf("#CampusNews", "#Pengumuman", "#Rektorat", "#KalenderAkademik")
                "Event" -> listOf("#EventCampus", "#Seminar", "#Workshop", "#MusicFest", "#Lomba")
                "Confession" -> listOf("#Confession", "#Curhat", "#Spotted", "#Funny", "#LoveLife")
                else -> listOf("#BeasiswaLPDP", "#InfoMagang", "#UjianTengahSemester", "#CampusLife", "#EventCampus")
            }
            _tags.value = newTags
            _isGeneratingTags.value = false
        }
    }

    // --- Pagination Logic ---

    fun loadPosts(reset: Boolean = false) {
        if (reset) {
            _posts.value = emptyList()
            lastVisibleDocument = null
            isLastPage = false
        }

        if (isLastPage && !reset) return
        if (_isLoading.value) return

        viewModelScope.launch {
            _isLoading.value = true
            try {
                val universityId = _currentViewUniversity.value
                if (universityId == UNIVERSITY_LOADING) return@launch

                val collected = mutableListOf<Post>()

                // Search and tag filtering happen on the client, after the server has
                // already applied limit(PAGE_SIZE). A page can therefore filter down to
                // nothing while more matches sit on the next page, which looked to the
                // user like "no results". Keep pulling pages until something matches.
                var pagesScanned = 0
                while (collected.isEmpty() && !isLastPage && pagesScanned < MAX_PAGES_PER_LOAD) {
                    pagesScanned++

                    val snapshot = buildFeedQuery(universityId).get().await()
                    if (snapshot.isEmpty) {
                        isLastPage = true
                        break
                    }

                    val page = snapshot.toObjects(Post::class.java)
                    lastVisibleDocument = snapshot.documents.lastOrNull()
                    // Measured against the raw page, not the filtered one: a short page
                    // is what tells us the collection is exhausted.
                    if (page.size < PAGE_SIZE) isLastPage = true

                    collected += page.filter(::matchesClientFilters)
                }

                _posts.value = if (reset) collected else _posts.value + collected
            } catch (e: Exception) {
                Log.e(TAG, "Could not load posts", e)
            } finally {
                _isLoading.value = false
            }
        }
    }

    private fun buildFeedQuery(universityId: String): Query {
        var query: Query = firestore.collection("posts")
            .whereEqualTo("universityId", universityId)

        if (_selectedCategoryFilter.value != CATEGORY_ALL) {
            query = query.whereEqualTo("category", _selectedCategoryFilter.value)
        }

        val orderByField = if (_currentSortType.value == SortType.POPULAR) "voteCount" else "timestamp"
        query = query.orderBy(orderByField, Query.Direction.DESCENDING)

        lastVisibleDocument?.let { query = query.startAfter(it) }

        return query.limit(PAGE_SIZE)
    }

    /**
     * Substring matching over the posts already fetched. This is not real search — it
     * cannot see posts that have not been paged in yet. Server-side full-text search
     * is the proper fix and is on the roadmap.
     */
    private fun matchesClientFilters(post: Post): Boolean {
        val searchText = _searchText.value
        val matchesSearch = searchText.isBlank() ||
            post.title.contains(searchText, ignoreCase = true) ||
            post.text.contains(searchText, ignoreCase = true) ||
            post.authorName.contains(searchText, ignoreCase = true)

        val tag = _selectedTag.value?.removePrefix("#")
        val matchesTag = tag == null ||
            post.tags.any { it.contains(tag, ignoreCase = true) } ||
            post.text.contains(tag, ignoreCase = true)

        return matchesSearch && matchesTag
    }

    fun loadMorePosts() {
        loadPosts(reset = false)
    }

    fun refreshPosts() {
        loadPosts(reset = true)
    }

    // --- Actions (Optimistic Updates) ---

    fun toggleLike(post: Post) {
        val userId = auth.currentUser?.uid ?: return
        
        // 1. Optimistic Update
        val isLiked = post.likedBy.contains(userId)
        val newLikeCount = if (isLiked) post.voteCount - 1 else post.voteCount + 1
        val newLikedBy = if (isLiked) post.likedBy - userId else post.likedBy + userId
        val updatedPost = post.copy(voteCount = newLikeCount, likedBy = newLikedBy)

        // Update list immediately
        _posts.value = _posts.value.map { if (it.postId == post.postId) updatedPost else it }

        // 2. Network Request
        val postRef = firestore.collection("posts").document(post.postId)
        firestore.runTransaction { transaction ->
            val snapshot = transaction.get(postRef)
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
            _posts.value = _posts.value.map { if (it.postId == post.postId) post else it }
        }
    }

    fun toggleBookmark(post: Post) {
        val userId = auth.currentUser?.uid ?: return
        val userRef = firestore.collection("users").document(userId)
        val currentSaved = _currentUserData.value?.savedPostIds ?: emptyList()

        if (currentSaved.contains(post.postId)) {
            userRef.update("savedPostIds", FieldValue.arrayRemove(post.postId))
        } else {
            userRef.update("savedPostIds", FieldValue.arrayUnion(post.postId))
        }
    }

    fun deletePost(post: Post) {
        val userId = auth.currentUser?.uid ?: return
        if (post.authorId == userId) {
            // Optimistic remove
            _posts.value = _posts.value.filter { it.postId != post.postId }
            
            firestore.collection("posts").document(post.postId).delete()
                .addOnFailureListener {
                    // Revert (reload)
                    loadPosts(reset = true)
                }
        }
    }

    fun updatePost(post: Post, newText: String) {
        val userId = auth.currentUser?.uid ?: return
        if (post.authorId == userId) {
            // Optimistic update
            val updatedPost = post.copy(text = newText)
            _posts.value = _posts.value.map { if (it.postId == post.postId) updatedPost else it }

            firestore.collection("posts").document(post.postId).update("text", newText)
                .addOnFailureListener {
                    // Revert
                    _posts.value = _posts.value.map { if (it.postId == post.postId) post else it }
                }
        }
    }
    
    // --- Groups & Users (Unchanged) ---
    private val _allUsersInUni = MutableStateFlow<List<User>>(emptyList())
    val allUsersInUni: StateFlow<List<User>> = _allUsersInUni.asStateFlow()

    private val _allGroupsInUni = MutableStateFlow<List<Group>>(emptyList())
    val allGroupsInUni: StateFlow<List<Group>> = _allGroupsInUni.asStateFlow()

    /** Campus whose directory is currently loaded, so a repeat call is a no-op. */
    private var directoryUniversityId: String? = null

    /**
     * Backs the people and groups tabs in search.
     *
     * SearchScreen calls this from an effect, so it can fire more than once for the
     * same campus. Both listeners used to be created every time and never removed,
     * leaving a new pair attached on each visit.
     */
    fun fetchAllUsersAndGroups(universityId: String) {
        if (universityId.isBlank() || universityId == directoryUniversityId) return
        directoryUniversityId = universityId

        listenerRegistrations += firestore.collection("users")
            .whereEqualTo("universityId", universityId)
            // Unbounded before this: every user on campus was downloaded and kept in
            // memory. A cap keeps reads predictable until search moves server-side.
            .limit(DIRECTORY_LIMIT)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Directory (users) listener failed", error)
                    return@addSnapshotListener
                }
                if (snapshot != null) _allUsersInUni.value = snapshot.toObjects(User::class.java)
            }

        listenerRegistrations += firestore.collection("groups")
            .whereEqualTo("universityId", universityId)
            .limit(DIRECTORY_LIMIT)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Directory (groups) listener failed", error)
                    return@addSnapshotListener
                }
                if (snapshot != null) _allGroupsInUni.value = snapshot.toObjects(Group::class.java)
            }
    }

    override fun onCleared() {
        listenerRegistrations.forEach { it.remove() }
        listenerRegistrations.clear()
        directoryUniversityId = null
        super.onCleared()
    }

    private companion object {
        const val TAG = "HomeViewModel"

        const val PAGE_SIZE = 10L
        const val CATEGORY_ALL = "All"

        /** Placeholder shown until the signed-in user's campus resolves. */
        const val UNIVERSITY_LOADING = "Loading..."

        /**
         * Upper bound on how many pages one load() will scan looking for a client-side
         * filter match. Without it a rare search term could walk the entire collection
         * in a single call.
         */
        const val MAX_PAGES_PER_LOAD = 5

        /** Cap on the people/groups directory fetched for search. */
        const val DIRECTORY_LIMIT = 100L
    }
}