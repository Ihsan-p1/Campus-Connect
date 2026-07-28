# CLAUDE.md

Guidance for Claude Code when working in this repository.

## What this is

CampusConnect+ — an Android social app for Indonesian university students. Kotlin,
Jetpack Compose, Firebase Auth + Firestore, Cloudinary for images.

Package: `io.github.ihsanp1.campusconnect`

This repo is maintained as a **job/internship portfolio piece**. That changes the bar in
one specific way: documentation accuracy outranks impressiveness. A previous version of
the docs claimed TensorFlow Lite, real-time chat and "Production Ready" for things that
did not exist, and that is the single worst thing that could be in here — an interviewer
who opens `ml/` and finds no TensorFlow stops believing everything else. Never describe
a capability the code does not have.

## Commands

```bash
./gradlew assembleDebug        # debug build
./gradlew assembleRelease      # release; first thing to check after touching R8/ProGuard
./gradlew test                 # unit tests (currently only a stub — see below)
./gradlew lint

firebase deploy --only firestore:rules,firestore:indexes
```

There is no CI yet. Builds must be run locally.

## Before you can build

Two files are required and neither is in git:

- `app/google-services.json` — from the Firebase console, registered against the package
  name above.
- `local.properties` — copy from `local.properties.example`. Needs
  `CLOUDINARY_CLOUD_NAME` and `CLOUDINARY_UPLOAD_PRESET`.

Without them Gradle sync fails on the google-services plugin.

## Architecture

MVVM with no repository layer. Screens collect `StateFlow`s from a ViewModel; each
ViewModel holds `FirebaseFirestore.getInstance()` directly.

```
app/src/main/java/io/github/ihsanp1/campusconnect/
├── data/model/         # Firestore documents + Campuses (shared campus list)
├── data/remote/        # CloudinaryUploader
├── ml/                 # TextClassifier — hand-written Naive Bayes moderation
├── presentation/       # auth, components, group, home, post, profile, search
├── ui/theme/           # Material 3 tokens
└── MainActivity.kt     # hosts every screen
```

Navigation is a manual `enum CurrentScreen` + `when` in `MainActivity`, with screen
arguments held in `remember` vars. `navigation-compose` is a declared dependency but is
not used. Migrating is item 2 on the roadmap.

## Things that are easy to get wrong here

**Firestore models and R8.** `proguard-rules.pro` has a `-keep` on
`...campusconnect.data.model.**`. `toObject()` maps documents reflectively by property
name, so without that rule R8 renames the fields and every query returns objects full of
defaults. It compiles fine and fails only at runtime, only in release. If the package is
ever renamed, update that rule.

**`allowed_nims` must be looked up by document id.** The rules allow `get` and deny
`list`, so a `whereEqualTo` query is rejected. Document ids follow
`{universityId}_{nim}`, e.g. `ITB_13520001`.

**Writes that touch paired fields must be a single update.** `joinGroup` writes `members`
and `memberCount` together because the rule requires them to change in the same
operation. Splitting it into two updates gets rejected.

**Commenting writes to someone else's post.** `commentCount` is incremented by whoever
comments, so the post update rule has an explicit carve-out. Do not "simplify" the post
rules to author-only — it silently breaks commenting after deploy.

**Never put a Cloudinary API key or secret in `BuildConfig`.** Uploads are unsigned by
design. Anything in `BuildConfig` ships inside the APK and is recoverable.

**`TextClassifier` is an `object` with an `init` block that calls `train()`.** Anything
`tokenize()` reads must be declared *above* that `init`, or it is still null when
training runs and the class fails to load.

**`voteCount` is the source of truth for like counts**, not `likedBy.size`. Both cards
must render the same field or the same post shows different numbers on different
screens.

## Conventions

- Comments explain **why**, not what changed. Do not leave `// ✅ FIX:` or
  `// PERBAIKAN` edit-history markers — they were all removed deliberately.
- Log tags come from a `private companion object { const val TAG = "..." }`. No emoji in
  log messages.
- User-facing strings are Indonesian; code, comments and commit messages are English.
- Listener registrations go into a `listenerRegistrations` list and are removed in
  `onCleared()`. If a load function is called from a `LaunchedEffect`, guard it with an
  "already observing this id" check.
- Prefer named arguments for calls with more than two parameters.

## Testing

`app/src/test` currently holds only the generated `assertEquals(4, 2 + 2)` stub. This is
not an oversight to paper over: with Firestore instantiated inside ViewModels there is
nothing to substitute. Real tests need the repository layer first. Do not add tests that
only assert against fakes you wired in for the occasion.

## Git

- Commits are authored by `ihsan-p1 <fathiihsanp@gmail.com>` only. Do **not** add a
  `Co-Authored-By` trailer.
- Ask before committing.
- Work on a branch; `main` tracks `origin/main`.
