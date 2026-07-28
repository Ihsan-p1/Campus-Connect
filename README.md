# CampusConnect+

An Android social app for Indonesian university students: a per-campus feed, interest
groups, and student verification against a campus roster. Built with Kotlin, Jetpack
Compose and Firebase.

<!--
Add a demo GIF here before sharing this repo. A 20–30 second capture of
login → feed → create post → comment does more than the rest of this README.
Record with:  adb shell screenrecord /sdcard/demo.mp4
![Demo](docs/demo.gif)
-->

---

## What it does

- **Per-campus feed** — posts are scoped to a university. You can browse other
  campuses read-only, but you can only post to your own.
- **Student verification** — a NIM (student number) is checked against an
  `allowed_nims` roster. Only verified students can post or create groups, and the
  check is enforced by Firestore security rules, not just by the app.
- **Groups** — per-campus interest groups with their own feed.
- **Posts** — title, body, image, category and tags; likes and comments, with edit and
  delete for the author.
- **On-device content moderation** — a Naive Bayes classifier screens post titles,
  bodies and comments before they are submitted.
- **Search** — across posts, people and groups within a campus.
- **Bookmarks and profiles** — save posts, edit your bio, major and social links.

### Not implemented

Stated plainly so nothing here oversells: there is **no direct messaging** and **no
personalised "For You" feed**. Both used to be navigation tabs leading to "Coming soon"
screens; they have been removed rather than left as dead ends.

---

## Tech stack

| Layer | Choice |
|---|---|
| Language | Kotlin, Coroutines + StateFlow |
| UI | Jetpack Compose, Material 3 |
| Architecture | MVVM (ViewModel per screen, unidirectional state) |
| Backend | Firebase Authentication + Cloud Firestore |
| Images | Cloudinary (unsigned upload preset), Coil for loading |
| Moderation | Naive Bayes classifier, written from scratch, runs on-device |

---

## Content moderation

`ml/TextClassifier.kt` is a multinomial Naive Bayes classifier implemented directly —
class priors, Laplace-smoothed likelihoods, log-space scoring and the tokenizer are all
in that one file, with no ML dependency and no model file to ship. Classification takes
well under a millisecond, so a post is screened before it ever reaches the network.

The tokenizer folds the usual evasions back onto the plain spelling before matching, so
`b0d0h`, `@njing`, `a.n.j.i.n.g` and `anjjjing` are all caught.

**What it does not do.** The vocabulary is a few dozen hand-picked terms, so recall is
low — anything phrased outside that list passes. It is bag-of-words, so it cannot see
negation: *"jangan bilang bodoh"* scores the same as the insult itself. And it runs on
the client, so it can be bypassed entirely by writing to Firestore directly. It is a
cheap first pass over casual abuse, not a safety system. Real moderation belongs on the
server, and that is on the roadmap below.

---

## Security

Firestore security rules live in [`firestore.rules`](firestore.rules) and are the app's
actual authorisation boundary. Client-side checks are treated as UX only, because anyone
with a valid ID token can talk to Firestore directly and skip the app.

What the rules enforce:

- **`verified` cannot be self-assigned.** The rule requires the flag to equal whether
  the campus + NIM pair actually exists in `allowed_nims`. Since `verified` is what
  gates posting and group creation, letting the client assert it would have made the
  whole verification feature decorative.
- **Posts carry their real author and campus.** `authorId` must be the caller, and
  `universityId` must match the author's own campus.
- **Non-authors may only like.** Any other field change on someone else's post is
  rejected, and a like may only add or remove the caller's own id.
- **The roster cannot be enumerated.** `allowed_nims` allows `get` but denies `list`, so
  a student can check their own number while nobody can download the list. This is why
  the client looks entries up by document id rather than querying.

One case worth calling out, because it is easy to get wrong: posting a comment
increments `commentCount` on someone else's post. A plain "only the author may update"
rule looks correct and silently breaks commenting the moment it is deployed, so the
rules carve out that single field explicitly.

**Image uploads use an unsigned Cloudinary preset.** The signed flow needs an API
secret, and anything the app reads at runtime is compiled into the APK where `strings`
can recover it — which would hand out write access to the whole media account.

### Known limitation

Firestore rules cannot restrict individual fields on read, and search needs to list
classmates, so any signed-in user can read another user's document — including their
email and NIM. The fix is to move those fields into an owner-only subcollection; that is
a data model change and is listed in the roadmap rather than papered over.

---

## Getting started

### 1. Firebase

1. Create a project in the [Firebase console](https://console.firebase.google.com/).
2. Add an Android app with package name `io.github.ihsanp1.campusconnect`.
3. Download `google-services.json` into `app/`. It is git-ignored — never commit it.
4. Enable **Authentication → Email/Password** and **Cloud Firestore**.

### 2. Cloudinary

1. Create a free account.
2. Go to **Settings → Upload → Upload presets → Add upload preset**, set signing mode to
   **Unsigned**, and note the preset name.
3. Copy `local.properties.example` to `local.properties` and fill in:
   ```properties
   CLOUDINARY_CLOUD_NAME=your_cloud_name
   CLOUDINARY_UPLOAD_PRESET=your_unsigned_preset_name
   ```

### 3. Deploy rules and indexes

```bash
npm install -g firebase-tools
firebase login
firebase deploy --only firestore:rules,firestore:indexes
```

The five composite indexes in `firestore.indexes.json` are required — the feed and group
queries are rejected without them.

### 4. Seed the student roster

Verification reads `allowed_nims` **by document id**, using the convention
`{universityId}_{nim}`:

| Document ID | Fields |
|---|---|
| `ITB_13520001` | `nim: "13520001"`, `universityId: "ITB"`, `role: "student"` |

Registering with a number that is not on the roster still succeeds — the account is
simply created unverified and cannot post.

### 5. Build

```bash
./gradlew assembleDebug
```

Release builds run R8 with shrinking. `proguard-rules.pro` keeps the Firestore data
models, because `toObject()` maps them reflectively and R8 would otherwise rename the
fields and hand back objects full of defaults — a failure that only appears at runtime.

---

## Project structure

```text
app/src/main/java/io/github/ihsanp1/campusconnect/
├── data/
│   ├── model/          # Firestore documents, plus the shared campus list
│   └── remote/         # CloudinaryUploader
├── ml/                 # TextClassifier (Naive Bayes moderation)
├── presentation/
│   ├── auth/           # Login, register, forgot password
│   ├── components/     # PostCard, ModernPostCard, bottom bar, bottom sheet
│   ├── group/          # Group list and group feed
│   ├── home/           # Main feed
│   ├── post/           # Create post, post detail, comments
│   ├── profile/        # Profile, my posts, saved posts
│   └── search/         # Search across posts, people and groups
├── ui/theme/           # Material 3 colour, type and shape tokens
└── MainActivity.kt     # Hosts every screen
```

---

## Known limitations

An honest list; each of these has a corresponding item in the roadmap.

- **Search only covers loaded posts.** Filtering happens on the client after pagination,
  so a match on a post that has not been paged in yet will not be found. Real full-text
  search needs a server-side index.
- **Navigation is a manual `enum` + `when`** in `MainActivity`, not Navigation-Compose.
  The system Back button does not walk a back stack, and screen state is not retained
  across rotation or process death.
- **ViewModels talk to Firestore directly.** There is no repository layer, so some logic
  (notably `toggleLike`) is duplicated across ViewModels and cannot be unit tested —
  `FirebaseFirestore.getInstance()` is not injectable as written.
- **Dark mode is incomplete.** The Material 3 token set is defined for both themes, but
  several screens still use hardcoded colours that override it.
- **No meaningful test coverage** yet, for the reason above.
- **Two post card components** (`PostCard` and `ModernPostCard`) render the same data in
  two styles on different screens.

## Roadmap

1. Repository layer + Hilt, so the duplicated logic collapses and ViewModels become
   testable. Everything else depends on this.
2. Migrate to Navigation-Compose: a real back stack, and state that survives rotation.
3. Replace the remaining hardcoded colours with theme tokens and finish dark mode.
4. Unit tests for the classifier, registration validation and the like/pagination logic.
5. Merge the two post cards into one component.
6. Server-side full-text search, and move moderation somewhere it cannot be bypassed.
7. Move `email` and `nim` into an owner-only subcollection.

---

## License

No license yet — all rights reserved. Open an issue if you would like to use any of this.
