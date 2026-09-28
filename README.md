# CampusConnect

CampusConnect is a modern, feature-rich Android application designed as a social and collaborative platform for university students. It enables students to connect, share ideas, ask questions, join university-specific or general interest groups, and browse curated campus resources.

## 🚀 Key Features

* **Dynamic Feed**: Browse, search, filter, and interact with posts across categories like Scholarship, Career, Tech, Event, Sports, Music, and more.
* **University-Specific Groups**: Join local campus groups to chat and coordinate events with peers.
* **Real-time Notifications & Chat**: Interactive real-time messaging between students.
* **On-device Content Moderation**: A hand-written Naive Bayes classifier (`TextClassifier`) screens each post body for toxic wording and rejects the post before it is saved.
* **Cloudinary Integration**: Fast and secure image uploads for post attachments.
* **Personalized Profile & Dashboard**: Keep track of user posts, saved articles, and verified student status.

## 🛠️ Technology Stack

* **Language**: Kotlin
* **UI Framework**: Jetpack Compose (Modern Declarative UI)
* **Backend**: Firebase Firestore (NoSQL database) & Firebase Auth (Authentication)
* **Image Hosting**: Cloudinary API
* **Machine Learning**: Naive Bayes text classifier in plain Kotlin, with no external model file
* **Async & State Flow**: Kotlin Coroutines & StateFlow (MVVM architecture)
* **Image Loading**: Coil

## 📦 Project Structure

```text
app/src/main/java/com/example/campusconnect1/
├── data/
│   └── model/             # Data Models (Post, Comment, Group, User, UiState)
├── ml/                    # Naive Bayes toxicity classifier
├── presentation/
│   ├── components/        # Reusable UI widgets (ModernPostCard, PostCard, BottomBar)
│   ├── group/             # Group screen & ViewModels
│   ├── home/              # Home feeds & ViewModels
│   ├── post/              # Post creation & details (commenting, editing, voting)
│   ├── profile/           # User profiles & saved posts
│   └── search/            # Search & discovery screens
└── MainActivity.kt        # Application Host & Navigation
```

## ⚙️ Configuration & Setup

To run this project locally, you need to configure the following services:

### 1. Firebase Configuration
1. Create a Firebase project in the [Firebase Console](https://console.firebase.google.com/).
2. Add an Android App with the package name `com.example.campusconnect1`.
3. Download `google-services.json` and place it in the `app/` directory.
4. Enable **Firestore Database** and **Firebase Authentication** (Email/Password).

### 2. Cloudinary Configuration
Create a Cloudinary account and add the credentials to your `local.properties` file:
```properties
CLOUDINARY_CLOUD_NAME=your_cloud_name
CLOUDINARY_API_KEY=your_api_key
CLOUDINARY_API_SECRET=your_api_secret
```

### 3. Build & Run
1. Open the project in **Android Studio**.
2. Sync Project with Gradle Files.
3. Build and run on an Emulator or physical device (API level 26+ recommended).
