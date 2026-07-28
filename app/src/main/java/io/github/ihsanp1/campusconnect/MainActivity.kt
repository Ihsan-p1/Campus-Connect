package io.github.ihsanp1.campusconnect

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import io.github.ihsanp1.campusconnect.presentation.auth.LoginScreen
import io.github.ihsanp1.campusconnect.presentation.auth.RegisterScreen
import io.github.ihsanp1.campusconnect.presentation.group.GroupFeedScreen
import io.github.ihsanp1.campusconnect.presentation.group.GroupListScreen
import io.github.ihsanp1.campusconnect.presentation.home.HomeScreen
import io.github.ihsanp1.campusconnect.presentation.post.CreatePostScreen
import io.github.ihsanp1.campusconnect.presentation.post.PostDetailScreen
import io.github.ihsanp1.campusconnect.presentation.profile.ProfileScreen
import io.github.ihsanp1.campusconnect.presentation.search.SearchScreen
import io.github.ihsanp1.campusconnect.presentation.components.ModernBottomNavBar
import io.github.ihsanp1.campusconnect.ui.theme.CampusConnectTheme
import com.google.firebase.auth.FirebaseAuth

// Enum untuk daftar layar yang tersedia
enum class CurrentScreen { LOGIN, REGISTER, FORGOT_PASSWORD, HOME, CREATE_POST, POST_DETAIL, PROFILE, GROUP_LIST, GROUP_FEED, SEARCH }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Offline persistence lets the feed render from cache before the network responds.
        val firestore = com.google.firebase.firestore.FirebaseFirestore.getInstance()
        firestore.firestoreSettings = com.google.firebase.firestore.FirebaseFirestoreSettings.Builder()
            .setPersistenceEnabled(true)
            .build()

        val auth = FirebaseAuth.getInstance()
        // Cek Login: Jika user ada -> Home, jika tidak -> Login
        val startScreen = if (auth.currentUser != null) CurrentScreen.HOME else CurrentScreen.LOGIN

        setContent {
            CampusConnectTheme {
                var currentScreen by remember { mutableStateOf(startScreen) }

                // Screen arguments are held here because navigation is still a manual
                // enum + when. Migrating to Navigation-Compose is tracked in the roadmap.
                var selectedPostId by remember { mutableStateOf("") }
                var selectedGroupId by remember { mutableStateOf<String?>(null) }

                // Set by HomeScreen once the user's campus resolves.
                var targetGroupUni by remember { mutableStateOf("") }

                // Lets PostDetail tell Home its data is stale without a full reload.
                var hasPostUpdates by remember { mutableStateOf(false) }

                // Index 2 in the bar itself is the gap reserved for the centre FAB,
                // so the tabs after it continue from 2 here.
                val bottomNavIndex = when (currentScreen) {
                    CurrentScreen.HOME -> 0
                    CurrentScreen.GROUP_LIST -> 1
                    CurrentScreen.SEARCH -> 2
                    CurrentScreen.PROFILE -> 3
                    else -> -1
                }

                Scaffold(
                    containerColor = Color.White,
                    bottomBar = {
                        if (bottomNavIndex >= 0) {
                            ModernBottomNavBar(
                                selectedItem = bottomNavIndex,
                                onHomeClick = { currentScreen = CurrentScreen.HOME },
                                onGroupsClick = { currentScreen = CurrentScreen.GROUP_LIST },
                                onCreateClick = {
                                    selectedGroupId = null
                                    currentScreen = CurrentScreen.CREATE_POST
                                },
                                onSearchClick = { currentScreen = CurrentScreen.SEARCH },
                                onProfileClick = { currentScreen = CurrentScreen.PROFILE }
                            )
                        }
                    }
                ) { innerPadding ->
                    // Konten Utama
                    Surface(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        color = MaterialTheme.colorScheme.background
                    ) {
                        when (currentScreen) {
                            // --- AUTHENTICATION ---
                            CurrentScreen.LOGIN -> {
                                LoginScreen(
                                    onLoginSuccess = { currentScreen = CurrentScreen.HOME },
                                    onNavigateToRegister = {
                                        currentScreen = CurrentScreen.REGISTER
                                    },
                                    onNavigateToForgotPassword = {
                                        currentScreen = CurrentScreen.FORGOT_PASSWORD
                                    }
                                )
                            }
                            CurrentScreen.REGISTER -> {
                                RegisterScreen(
                                    onRegisterSuccess = { currentScreen = CurrentScreen.HOME },
                                    onNavigateToLogin = { currentScreen = CurrentScreen.LOGIN }
                                )
                            }
                            CurrentScreen.FORGOT_PASSWORD -> {
                                io.github.ihsanp1.campusconnect.presentation.auth.ForgotPasswordScreen(
                                    onBack = { currentScreen = CurrentScreen.LOGIN }
                                )
                            }

                            // --- HOME ---
                            CurrentScreen.HOME -> {
                                HomeScreen(
                                    needsRefresh = hasPostUpdates,
                                    onRefreshComplete = { hasPostUpdates = false },
                                    onFabClick = {
                                        selectedGroupId = null
                                        currentScreen = CurrentScreen.CREATE_POST
                                    },
                                    onLogout = { this@MainActivity.recreate() },
                                    onPostClick = { postId ->
                                        selectedPostId = postId
                                        currentScreen = CurrentScreen.POST_DETAIL
                                    },
                                    onProfileClick = { currentScreen = CurrentScreen.PROFILE },

                                    // Keeps the Groups tab pointed at the campus being viewed.
                                    onUniversityChange = { uni ->
                                        targetGroupUni = uni
                                    },

                                    onSearchClick = {
                                        currentScreen = CurrentScreen.SEARCH
                                    }
                                )
                            }

                            // --- SEARCH ---
                            CurrentScreen.SEARCH -> {
                                SearchScreen(
                                    currentUniversityId = targetGroupUni,
                                    onBack = { currentScreen = CurrentScreen.HOME },
                                    onPostClick = { postId ->
                                        selectedPostId = postId
                                        currentScreen = CurrentScreen.POST_DETAIL
                                    }
                                )
                            }

                            // --- GROUPS ---
                            CurrentScreen.GROUP_LIST -> {
                                GroupListScreen(
                                    targetUniversityId = targetGroupUni,
                                    onBack = { currentScreen = CurrentScreen.HOME },
                                    onGroupClick = { groupId ->
                                        selectedGroupId = groupId
                                        currentScreen = CurrentScreen.GROUP_FEED
                                    }
                                )
                            }

                            CurrentScreen.GROUP_FEED -> {
                                if (selectedGroupId != null) {
                                    GroupFeedScreen(
                                        groupId = selectedGroupId!!,
                                        onBack = {
                                            selectedGroupId = null
                                            currentScreen = CurrentScreen.GROUP_LIST
                                        },
                                        onCreatePostClick = { groupId ->
                                            currentScreen = CurrentScreen.CREATE_POST
                                        },
                                        onPostClick = { postId ->
                                            selectedPostId = postId
                                            currentScreen = CurrentScreen.POST_DETAIL
                                        }
                                    )
                                }
                            }

                            // --- PROFILE ---
                            CurrentScreen.PROFILE -> {
                                ProfileScreen(
                                    onBack = { currentScreen = CurrentScreen.HOME },
                                    onPostClick = { postId ->
                                        selectedPostId = postId
                                        currentScreen = CurrentScreen.POST_DETAIL
                                    },
                                    onLogout = { this@MainActivity.recreate() }
                                )
                            }

                            // --- CREATE & DETAIL ---
                            CurrentScreen.CREATE_POST -> {
                                CreatePostScreen(
                                    groupId = selectedGroupId,
                                    onPostSuccess = {
                                        if (selectedGroupId != null) currentScreen =
                                            CurrentScreen.GROUP_FEED
                                        else currentScreen = CurrentScreen.HOME
                                    },
                                    onBack = {
                                        if (selectedGroupId != null) currentScreen =
                                            CurrentScreen.GROUP_FEED
                                        else currentScreen = CurrentScreen.HOME
                                    }
                                )
                            }

                            CurrentScreen.POST_DETAIL -> {
                                PostDetailScreen(
                                    postId = selectedPostId,
                                    onBack = { currentScreen = CurrentScreen.HOME },
                                    onPostUpdated = { hasPostUpdates = true }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}