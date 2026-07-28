# CampusConnect+ — Technical Notes

Companion to the [README](README.md). This covers the data model, the reasoning behind
the design decisions, and the findings from a security and correctness audit of the
codebase.

---

## 1. Architecture

MVVM, one ViewModel per screen, unidirectional state:

```
Compose screen  ──collects──▶  StateFlow  ──owned by──▶  ViewModel  ──▶  Firestore SDK
      │                                                      ▲
      └──────────────────── events ─────────────────────────┘
```

Screens are stateless with respect to data: they collect `StateFlow`s and emit events.
All mutations go through the ViewModel.

**There is deliberately no repository layer yet.** Each ViewModel holds
`FirebaseFirestore.getInstance()` directly. This is the biggest structural weakness in
the project and it has one concrete consequence worth naming: the Firestore instance is
not injectable, so ViewModel logic cannot be unit tested at all. Introducing a
repository layer with Hilt is item 1 on the roadmap, and every other refactor depends
on it.

### Realtime versus one-shot reads

Both are used, chosen per screen:

| Data | Strategy | Why |
|---|---|---|
| Main feed | Paginated `get()` | Needs `startAfter` cursors; a snapshot listener cannot paginate |
| Post detail, comments | `addSnapshotListener` | Comments should appear without a refresh |
| Profile, my posts | `addSnapshotListener` | Small, bounded result sets |
| Group header and feed | `addSnapshotListener` | Membership and posts change while the screen is open |

Every listener registration is stored and released in `onCleared()`. Listeners attached
from a `LaunchedEffect` are also guarded by an "already observing this id" check, since
an effect can re-run for the same argument and would otherwise stack up a second
listener writing into the same `StateFlow`.

### Optimistic updates

Likes, bookmarks and comment counts apply to local state immediately and revert on
failure. The Firestore write itself runs inside `runTransaction`, so two people liking
the same post at once cannot lose an increment.

---

## 2. Data model

Firestore is schemaless, so the shape is defined by `data/model/DataModels.kt`.

### `users/{uid}`

| Field | Notes |
|---|---|
| `uid`, `email`, `fullName` | Identity |
| `universityId` | Campus code, e.g. `ITB`. Must match an entry in `Campuses` |
| `nim` | Student number |
| `verified` | **Immutable from the client.** Set at registration, checked by rules |
| `profilePictureUrl` | Cloudinary URL; empty means fall back to an initial |
| `bio`, `major`, `instagram`, `linkedin`, `github`, `interests` | Profile |
| `savedPostIds` | Bookmarks, as an array of post ids |

### `posts/{postId}`

Author name and avatar are **denormalised** onto the post. The feed would otherwise need
a second read per post just to render a name, which is the classic N+1 on a list screen.
The trade-off is that renaming a profile does not retroactively update old posts; for a
feed that is acceptable, and arguably correct.

| Field | Notes |
|---|---|
| `authorId`, `authorName`, `authorAvatarUrl`, `authorVerified` | Denormalised author |
| `universityId` | Campus scope; rules enforce it matches the author's own |
| `title`, `text`, `imageUrl`, `category`, `tags` | Content |
| `timestamp`, `createdAt` | Sort key, plus a millis copy for relative formatting |
| `voteCount`, `likedBy` | `voteCount` is the single source of truth for the UI |
| `commentCount` | Maintained by comment writes |
| `groupId`, `groupName` | Set when posted in a group; name denormalised for the badge |

### `posts/{postId}/comments/{commentId}`

A subcollection, so comments are not loaded with the post and a post document cannot
approach the 1 MB limit as a thread grows.

### `groups/{groupId}`

A `members` array plus a `memberCount`. The count is redundant but avoids reading the
whole array to display a number. Rules require both to change in the same write, so they
cannot drift apart.

### `allowed_nims/{universityId}_{nim}`

The verification roster. The document id **is** the composite key. That is not a
stylistic choice: rules allow `get` but deny `list`, so an existence check has to be a
document lookup — a query would count as a list operation and be denied.

### Indexes

Firestore needs a composite index for equality-plus-order-by. Five are declared in
`firestore.indexes.json`:

| Query | Index |
|---|---|
| Feed, by popularity | `universityId` + `voteCount desc` |
| Feed, by newest | `universityId` + `timestamp desc` |
| Feed + category, by popularity | `universityId` + `category` + `voteCount desc` |
| Feed + category, by newest | `universityId` + `category` + `timestamp desc` |
| Group feed | `groupId` + `timestamp desc` |

---

## 3. Security audit

Findings from reviewing the codebase against the threat model *"an attacker holds a
valid ID token and talks to Firestore directly, ignoring the app"*.

### Finding 1 — Cloudinary API secret shipped inside the APK (critical)

`CLOUDINARY_API_KEY` and `CLOUDINARY_API_SECRET` were read from `local.properties` into
`BuildConfig`. Keeping them out of git is not the same as keeping them off the device:
`BuildConfig` fields compile to string constants, and `isMinifyEnabled` was `false`, so
`strings` on the APK recovered them. That is full write access to the media account.

**Fixed** by switching to an unsigned upload preset, which needs only the cloud name and
preset name — both public identifiers. R8 and resource shrinking are now on for release.

### Finding 2 — the entire permission model was client-side (critical)

There were no security rules at all. "Only verified students can post", "only the author
can delete", campus scoping — all of it lived in Kotlin, which an attacker simply does
not run. Worst of all, the client wrote its own `verified` flag during registration, and
that flag is exactly what gates posting and group creation.

**Fixed** by `firestore.rules`, which forces `verified` to equal the roster lookup,
requires posts to carry the caller's own id and campus, and restricts non-authors to the
like fields alone.

*Implementation note:* commenting increments `commentCount` on another user's post, so
the post update rule needs an explicit carve-out for that one field. A straightforward
"author only" rule reads correctly and breaks commenting in production.

### Finding 3 — missing ownership checks (high)

`deletePost`, `editPost`, `deleteComment` and `editComment` in `PostDetailViewModel` had
no author check at all, unlike their equivalents in the other ViewModels. With no rules
deployed, that was delete-any-post by omission.

**Fixed** in both places — rules as the boundary, a client check to avoid a pointless
rejected round trip.

### Finding 4 — cleartext traffic permitted (medium)

`android:usesCleartextTraffic="true"` allowed plaintext HTTP. Firebase and Cloudinary are
HTTPS-only, so it bought nothing and widened the attack surface. **Removed.**

### Finding 5 — orphaned auth accounts (medium)

Registration created the Auth account first and wrote the profile document second, with
no rollback. Any failure in between left an account that could sign in but had no
profile, and the app then dead-ended on "Profile tidak ditemukan" permanently, with no
in-app way to recover.

**Fixed:** input is validated before any network call, and a failed profile write deletes
the account that was just created.

### Finding 6 — moderation gaps (medium)

Only the post body was screened. Comments were not checked at all, so the exact words
rejected in a post could be posted underneath it instead. Titles were unchecked too. A
dead `checkToxicity()` with three hardcoded words sat unused in `PostDetailViewModel`.

**Fixed:** titles and comments now go through the classifier, the dead function is gone,
and the tokenizer folds leetspeak, inserted punctuation and stretched letters before
matching.

---

## 4. Correctness findings

Bugs found in the same pass. Every one of them was silent — nothing crashed, the feature
just quietly did not work.

| # | Symptom | Cause |
|---|---|---|
| 1 | Tag filter never matched new posts | The screen had a tag editor but never passed `tags` to `createPost` |
| 2 | Group badge never appeared | `groupName` was never written |
| 3 | Same post showed different like counts on different screens | One card rendered `voteCount`, the other `likedBy.size` |
| 4 | Feed looked empty while searching | Client-side filters run after `limit(10)`, so a page could filter to zero with matches on the next |
| 5 | Listeners accumulated on every screen visit | Three listeners were never tracked or removed, and are attached from effects that re-run |
| 6 | Students at two campuses could not register | The form and the feed kept separate campus lists that had drifted |
| 7 | Bookmark button did nothing on two screens | `onBookmarkClick = { /* TODO */ }` with `isBookmarked` hardcoded to `false` |
| 8 | Comment likes did not update optimistically | `Comment` carried both `id` and `commentId`; writes used one, state matching used the other |
| 9 | Saved posts loaded slowly | One sequential `get()` per bookmark — 20 bookmarks, 20 round trips |
| 10 | The whole Groups feature was unreachable | Nothing navigated to it; the bottom bar mapped it to the FAB spacer index |
| 11 | App crashed on a group creation error | `throw` inside `viewModelScope`, with a comment claiming the UI would catch it |
| 12 | Gradle sync failed | `coreKtx = "1.TYPE_UNSPECIFIED.1"` in the version catalog |

Finding 10 is the one worth dwelling on: roughly 700 lines across two screens and two
ViewModels were fully implemented and completely unreachable, because
`CurrentScreen.GROUP_LIST` was only ever assigned by the group feed's own Back button.
Hand-rolled `enum` navigation makes that easy to miss — a `NavHost` route with no callers
is far more visible. It is part of why Navigation-Compose is high on the roadmap.

---

## 5. Performance notes

- **Saved posts** use a chunked `whereIn` (ten ids per query, chunks running
  concurrently) instead of one `get()` per id. Twenty bookmarks go from twenty
  sequential round trips to two concurrent ones.
- **Image staging** for upload happens on `Dispatchers.IO`; the URI-to-file copy
  previously ran on the main thread.
- **The people directory** used to fetch every user on a campus with no limit. Capped at
  100 until search moves server-side.
- **Offline persistence** is enabled, so the feed renders from cache before the network
  responds.
- **Uploads are cancellable** — leaving the screen cancels the request instead of
  leaving a coroutine suspended forever.

---

## 6. Testing

Currently none worth the name. That is a direct consequence of the missing repository
layer in section 1: with `FirebaseFirestore.getInstance()` held as a ViewModel property,
there is nothing to substitute in a test.

Once repositories exist, the first tests should cover, in order:

1. `TextClassifier` — toxic, safe, leetspeak, empty input, very long input
2. Registration validation and the rollback path
3. `toggleLike` — the optimistic update and the revert on failure
4. Pagination — last page, a page that filters to empty, reset

Firestore rules can be tested independently with `@firebase/rules-unit-testing` against
the emulator, and are a good starting point because they encode the security model.

---

## 7. Roadmap

In dependency order:

1. **Repository layer + Hilt.** Unblocks testing and removes the duplicated
   `toggleLike`. Everything below assumes this exists.
2. **Navigation-Compose.** Back stack, deep links, and state that survives rotation and
   process death.
3. **Finish the design system.** Replace the remaining hardcoded colours with the
   Material 3 tokens that are already defined, so dark mode works end to end.
4. **Tests**, per section 6.
5. **Merge `PostCard` and `ModernPostCard`** into one component with a variant flag.
6. **Server-side search and moderation** — a full-text index, and moderation somewhere
   the client cannot bypass.
7. **Move `email` and `nim`** into an owner-only subcollection, since rules cannot
   restrict fields on read.
