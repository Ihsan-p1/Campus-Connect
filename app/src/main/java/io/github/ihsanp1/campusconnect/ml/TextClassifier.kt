package io.github.ihsanp1.campusconnect.ml

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.ln

/**
 * A multinomial Naive Bayes classifier for first-pass content moderation.
 *
 * Written from scratch — priors, Laplace-smoothed likelihoods and tokenizer — and it
 * runs entirely on-device, so there is no model file to ship and no network round
 * trip before a post can be submitted.
 *
 * Known limitations, stated plainly because this is not a content-safety system:
 *  - the vocabulary is a few dozen hand-picked terms, so recall is low; anything
 *    phrased outside that list passes
 *  - it classifies bag-of-words, so negation and quoting are invisible to it
 *    ("jangan bilang bodoh" scores the same as the insult itself)
 *  - normalisation covers the obvious evasions only (see [tokenize])
 *
 * It is meant to catch casual abuse cheaply, not to be relied on as the last line of
 * defence. Anything stronger belongs server-side, where it cannot be bypassed by
 * talking to Firestore directly.
 */
object TextClassifier {

    // --- 1. Training Data (Embedded) ---
    // In a real app, this could be loaded from a JSON file or updated remotely.
    private val toxicData = listOf(
        "bodoh", "goblok", "tolol", "anjing", "babi", "bangsat", "kampret",
        "mati aja", "bunuh diri", "sampah", "jelek banget", "idiot", "moron",
        "stupid", "fuck", "shit", "bitch", "asshole", "kill yourself", "hate you",
        "dasar bego", "otak udang", "tidak berguna", "menjijikkan",
        "saya akan bunuh diri", "ingin mati", "i want to die", "go to hell",
        "dasar lemah", "pecundang", "loser", "freak", "suck"
    )

    private val safeData = listOf(
        "hebat", "keren", "bagus", "terima kasih", "semangat", "selamat",
        "good job", "nice", "awesome", "thank you", "congrats", "love it",
        "belajar", "kuliah", "kampus", "dosen", "mahasiswa", "tugas",
        "buku", "perpustakaan", "diskusi", "kelompok", "teman", "sahabat",
        "hari yang indah", "semoga sukses", "jangan menyerah", "ayo berjuang",
        "test", "testing", "hello", "check", "coba", "percobaan", "halo", "hai"
    )

    // --- 2. Normalisation tables ---
    // Declared above `init` on purpose: `init` calls train(), which tokenizes, so
    // anything tokenize() touches has to be initialised by then. In a Kotlin object
    // that means declaring it earlier in the file.

    private val LEET_SUBSTITUTIONS = mapOf(
        '0' to 'o', '1' to 'i', '3' to 'e', '4' to 'a',
        '5' to 's', '7' to 't', '@' to 'a', '$' to 's'
    )

    /** Three or more of the same letter in a row, collapsed to one. */
    private val REPEATED_LETTERS = Regex("([a-z])\\1{2,}")

    // --- 3. Model State ---
    private var logPriorToxic: Double = 0.0
    private var logPriorSafe: Double = 0.0
    private val logLikelihoodToxic = mutableMapOf<String, Double>()
    private val logLikelihoodSafe = mutableMapOf<String, Double>()
    private val vocab = mutableSetOf<String>()

    init {
        train()
    }

    // --- 4. Training Logic ---
    private fun train() {
        val toxicDocs = toxicData.map { tokenize(it) }
        val safeDocs = safeData.map { tokenize(it) }

        // Calculate Priors
        val totalDocs = toxicDocs.size + safeDocs.size
        logPriorToxic = ln(toxicDocs.size.toDouble() / totalDocs)
        logPriorSafe = ln(safeDocs.size.toDouble() / totalDocs)

        // Build Vocabulary
        toxicDocs.forEach { vocab.addAll(it) }
        safeDocs.forEach { vocab.addAll(it) }

        // Calculate Likelihoods
        val toxicWordCounts = countWords(toxicDocs)
        val safeWordCounts = countWords(safeDocs)

        val totalToxicWords = toxicWordCounts.values.sum()
        val totalSafeWords = safeWordCounts.values.sum()
        val vocabSize = vocab.size

        // Laplace Smoothing (Add-1 Smoothing)
        for (word in vocab) {
            val countInToxic = toxicWordCounts[word] ?: 0
            val countInSafe = safeWordCounts[word] ?: 0

            logLikelihoodToxic[word] = ln((countInToxic + 1).toDouble() / (totalToxicWords + vocabSize))
            logLikelihoodSafe[word] = ln((countInSafe + 1).toDouble() / (totalSafeWords + vocabSize))
        }
    }

    // --- 5. Classification Logic ---

    /**
     * Scores [text] and reports whether it looks toxic.
     *
     * Probabilities are accumulated in log space; multiplying dozens of small
     * probabilities directly would underflow to zero. Tokens outside the vocabulary
     * contribute nothing, so they cannot sway the result either way.
     */
    suspend fun classify(text: String): ClassificationResult = withContext(Dispatchers.Default) {
        var logProbToxic = logPriorToxic
        var logProbSafe = logPriorSafe

        for (token in tokenize(text)) {
            logProbToxic += logLikelihoodToxic[token] ?: continue
            logProbSafe += logLikelihoodSafe[token] ?: continue
        }

        // The margin is a log-odds ratio, not a probability: positive leans toxic,
        // negative leans safe, and near zero means the text said nothing either way.
        val margin = logProbToxic - logProbSafe

        ClassificationResult(isToxic = margin > 0, confidence = margin)
    }

    // --- 6. Helper Functions ---

    /**
     * Folds the common ways people dodge a word list back onto the plain spelling,
     * before the text is matched against the vocabulary:
     *
     *  - leetspeak digits and symbols: `b0d0h` and `@njing` become `bodoh`, `anjing`
     *  - punctuation inserted between letters: `a.n.j.i.n.g` becomes `anjing`
     *  - stretched letters: `anjjjing` becomes `anjing`
     *
     * Runs of exactly two letters are left alone, because plenty of real Indonesian
     * words have them (`maaf`, `saat`) and collapsing those would mangle the text.
     */
    private fun tokenize(text: String): List<String> {
        val deLeeted = buildString(text.length) {
            // Locale.ROOT, not the device locale: lowercasing "I" in Turkish yields a
            // dotless i and would stop matching the vocabulary.
            for (character in text.lowercase(Locale.ROOT)) {
                append(LEET_SUBSTITUTIONS[character] ?: character)
            }
        }

        return deLeeted
            // Dropping punctuation rather than replacing it with a space is deliberate:
            // it is what rejoins "a.n.j.i.n.g" into a single token.
            .replace(Regex("[^a-z\\s]"), "")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .map { word -> word.replace(REPEATED_LETTERS, "$1") }
    }


    private fun countWords(docs: List<List<String>>): Map<String, Int> {
        val counts = mutableMapOf<String, Int>()
        for (doc in docs) {
            for (word in doc) {
                counts[word] = (counts[word] ?: 0) + 1
            }
        }
        return counts
    }
}

data class ClassificationResult(
    val isToxic: Boolean,
    val confidence: Double
)
