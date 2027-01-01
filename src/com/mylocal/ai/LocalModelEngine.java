package com.mylocal.ai;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.util.*;

/**
 * A real on-device trainable language model with persistent, unlimited memory.
 * - Starts with minimal English seed grammar only (no world knowledge).
 * - Remembers EVERYTHING you teach (facts, prompt->response examples, free text) with no caps.
 * - Persists training data to disk and derives n-gram weights & vocabulary from it.
 * - Forgetting an item removes it everywhere AND rebuilds weights so nothing of it remains.
 */
public class LocalModelEngine {
    private static final Random RNG = new Random();

    private static final String[] SEED_SENTENCES = new String[] {
        "Hello. I am a local AI model.",
        "I learn from what you teach me.",
        "Please teach me about this.",
        "I do not know that yet. Please teach me.",
        "Thank you. You are welcome.",
        "Yes, I can learn that.",
        "What is your name? Tell me your name.",
        "You can train me with examples."
    };

    public static class MemoryEntry {
        public final String token; // unique stable handle for forgetting
        public final String kind;  // "fact", "qa", "text"
        public final String title; // prompt or text
        public final String body;  // answer (for qa)
        public MemoryEntry(String token, String kind, String title, String body) {
            this.token = token; this.kind = kind; this.title = title; this.body = body;
        }
        public String displayLabel() {
            if ("qa".equals(kind)) return "[Q&A] " + (title.isEmpty() ? "(any)" : title) + " → " + body;
            if ("fact".equals(kind)) return "[Fact] " + title;
            return "[Text] " + title;
        }
        public String searchableText() {
            if ("qa".equals(kind)) return (title + " " + body).toLowerCase(Locale.US);
            return title.toLowerCase(Locale.US);
        }
    }

    private final Context ctx;
    private String modelName = "MyModel";
    private String modelId = "default";

    // Complete learned memory — NEVER truncated
    private final List<String> knowledge = new ArrayList<String>();
    private final List<String[]> examples = new ArrayList<String[]>(); // {prompt, response}
    private final List<String> corpus = new ArrayList<String>();       // free text sentences taught
    private final List<String> restrictions = new ArrayList<String>();

    // Derived weights (rebuilt from memory on load/forget so forgetting is exact)
    private final Map<String, Map<String, Integer>> transitions = new HashMap<String, Map<String, Integer>>();
    private final Set<String> vocab = new LinkedHashSet<String>();

    private int trainedSamples = 0;
    private long lastTrained = 0;

    public LocalModelEngine(Context ctx, String modelId) {
        this.ctx = ctx.getApplicationContext();
        this.modelId = safeId(modelId);
        load();
        rebuildModelFromMemory();
    }

    public static String safeId(String s) {
        if (s == null || s.trim().isEmpty()) return "default";
        return s.trim().replaceAll("[^a-zA-Z0-9._-]", "_").toLowerCase();
    }

    private File modelDir() {
        File d = new File(ctx.getFilesDir(), "models/" + modelId);
        if (!d.exists()) d.mkdirs();
        return d;
    }
    private File stateFile() { return new File(modelDir(), "state.json"); }
    private File corpusFile() { return new File(modelDir(), "corpus.txt"); }

    public synchronized String getModelName() { return modelName; }
    public synchronized void setModelName(String name) {
        if (name != null && !name.trim().isEmpty()) { modelName = name.trim(); save(); }
    }
    public synchronized String getModelId() { return modelId; }
    public synchronized int getTrainedSamples() { return trainedSamples; }
    public synchronized int getVocabSize() { return vocab.size(); }
    public synchronized int getKnowledgeCount() { return knowledge.size(); }
    public synchronized int getRestrictionCount() { return restrictions.size(); }
    public synchronized int getExampleCount() { return examples.size(); }
    public synchronized int getTextMemoryCount() { return corpus.size(); }
    public synchronized int getTotalMemoryCount() { return knowledge.size() + examples.size() + corpus.size(); }

    public synchronized List<String> getKnowledge() { return new ArrayList<String>(knowledge); }
    public synchronized List<String> getRestrictions() { return new ArrayList<String>(restrictions); }
    public synchronized List<String[]> getExamples() { return new ArrayList<String[]>(examples); }

    public synchronized List<MemoryEntry> listMemory() {
        List<MemoryEntry> out = new ArrayList<MemoryEntry>();
        for (int i = 0; i < knowledge.size(); i++) {
            String t = knowledge.get(i);
            out.add(new MemoryEntry("fact:" + t, "fact", t, ""));
        }
        for (int i = 0; i < examples.size(); i++) {
            String[] p = examples.get(i);
            out.add(new MemoryEntry("qa:" + p[0] + "\u0001" + p[1], "qa", p[0], p[1]));
        }
        for (int i = 0; i < corpus.size(); i++) {
            String t = corpus.get(i);
            out.add(new MemoryEntry("text:" + t, "text", t, ""));
        }
        return out;
    }

    public synchronized void resetModel() {
        knowledge.clear();
        examples.clear();
        corpus.clear();
        restrictions.clear();
        trainedSamples = 0;
        lastTrained = 0;
        rebuildModelFromMemory();
        save();
    }

    public synchronized void trainExample(String prompt, String response) {
        if (response == null || response.trim().isEmpty()) return;
        String p = prompt == null ? "" : prompt.trim();
        String r = response.trim();
        boolean exists = false;
        for (String[] ex : examples) {
            if (ex[0].equals(p) && ex[1].equals(r)) { exists = true; break; }
        }
        if (!exists) examples.add(new String[]{p, r});
        // Learn prompt and response grammar; reinforcement from repetition
        learnTokensIntoModel(p);
        learnTokensIntoModel(r);
        trainedSamples++;
        lastTrained = System.currentTimeMillis();
        save();
    }

    public synchronized void trainText(String text) {
        if (text == null || text.trim().isEmpty()) return;
        String[] lines = text.split("\\n+");
        for (String line : lines) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            String[] pair = parsePair(t);
            if (pair != null) {
                trainExample(pair[0], pair[1]);
            } else {
                String[] sentences = t.split("(?<=[.!?])\\s+");
                for (String s : sentences) {
                    String st = s.trim();
                    if (st.isEmpty()) continue;
                    addTextToCorpus(st);
                    learnTokensIntoModel(st);
                    trainedSamples++;
                }
            }
        }
        lastTrained = System.currentTimeMillis();
        save();
    }

    private void addTextToCorpus(String st) {
        String clean = st.replace("\n", " ").replace("\r", " ").trim();
        if (clean.isEmpty()) return;
        if (!corpus.contains(clean)) corpus.add(clean);
    }

    private String[] parsePair(String t) {
        String lower = t.toLowerCase(Locale.US);
        if (lower.startsWith("q:") && lower.contains("a:")) {
            int a = lower.indexOf("a:");
            String q = t.substring(2, a).trim();
            String ans = t.substring(a + 2).trim();
            if (!q.isEmpty() && !ans.isEmpty()) return new String[]{q, ans};
        }
        int arrow = t.indexOf("=>");
        if (arrow > 0) {
            String q = t.substring(0, arrow).trim();
            String ans = t.substring(arrow + 2).trim();
            if (!q.isEmpty() && !ans.isEmpty()) return new String[]{q, ans};
        }
        int tab = t.indexOf("\t");
        if (tab > 0) {
            String q = t.substring(0, tab).trim();
            String ans = t.substring(tab + 1).trim();
            if (!q.isEmpty() && !ans.isEmpty()) return new String[]{q, ans};
        }
        return null;
    }

    public synchronized void addKnowledge(String fact) {
        if (fact == null || fact.trim().isEmpty()) return;
        String f = fact.trim().replace("\n", " ");
        if (!knowledge.contains(f)) knowledge.add(f);
        learnTokensIntoModel(f);
        trainedSamples++;
        lastTrained = System.currentTimeMillis();
        save();
    }

    public synchronized boolean removeKnowledge(int index) {
        if (index < 0 || index >= knowledge.size()) return false;
        knowledge.remove(index);
        afterMemoryChange();
        return true;
    }

    public synchronized boolean removeExample(int index) {
        if (index < 0 || index >= examples.size()) return false;
        examples.remove(index);
        afterMemoryChange();
        return true;
    }

    /** Forget specific items chosen by the user (via tokens from listMemory()). */
    public synchronized int forgetByTokens(Collection<String> tokens) {
        if (tokens == null || tokens.isEmpty()) return 0;
        Set<String> want = new HashSet<String>(tokens);
        int removed = 0;

        for (int i = knowledge.size() - 1; i >= 0; i--) {
            if (want.contains("fact:" + knowledge.get(i))) { knowledge.remove(i); removed++; }
        }
        for (int i = examples.size() - 1; i >= 0; i--) {
            String[] ex = examples.get(i);
            if (want.contains("qa:" + ex[0] + "\u0001" + ex[1])) { examples.remove(i); removed++; }
        }
        for (int i = corpus.size() - 1; i >= 0; i--) {
            if (want.contains("text:" + corpus.get(i))) { corpus.remove(i); removed++; }
        }
        if (removed > 0) afterMemoryChange();
        return removed;
    }

    /** Forget every learned item containing the given text/keyword. */
    public synchronized int forgetMatching(String query) {
        if (query == null) return 0;
        String q = query.trim().toLowerCase(Locale.US);
        if (q.isEmpty()) return 0;
        List<String> toRemove = new ArrayList<String>();
        for (MemoryEntry m : listMemory()) {
            if (m.searchableText().contains(q)) toRemove.add(m.token);
        }
        return forgetByTokens(toRemove);
    }

    private void afterMemoryChange() {
        rebuildModelFromMemory();
        lastTrained = System.currentTimeMillis();
        save();
    }

    public synchronized void addRestriction(String rule) {
        if (rule == null || rule.trim().isEmpty()) return;
        String r = rule.trim();
        if (!restrictions.contains(r)) {
            restrictions.add(r);
            save();
        }
    }

    public synchronized boolean removeRestriction(int index) {
        if (index < 0 || index >= restrictions.size()) return false;
        restrictions.remove(index);
        save();
        return true;
    }

    // ================= MODEL WEIGHTS =================

    private void rebuildModelFromMemory() {
        transitions.clear();
        vocab.clear();
        // Base English grammar seed (not user memory)
        for (String s : SEED_SENTENCES) learnTokensIntoModel(s);
        // Everything the user taught
        for (String k : knowledge) learnTokensIntoModel(k);
        for (String[] ex : examples) {
            if (!ex[0].isEmpty()) learnTokensIntoModel(ex[0]);
            learnTokensIntoModel(ex[1]);
        }
        for (String c : corpus) learnTokensIntoModel(c);
    }

    private void learnTokensIntoModel(String text) {
        List<String> tokens = tokenize(text);
        if (tokens.isEmpty()) return;
        for (String tk : tokens) vocab.add(tk);

        List<String> padded = new ArrayList<String>();
        padded.add("<s>");
        padded.addAll(tokens);
        padded.add("</s>");

        // Build contexts of order 1 and 2 (keeps memory footprint reasonable while exact)
        for (int n = 1; n <= 2; n++) {
            for (int i = 0; i + n < padded.size(); i++) {
                StringBuilder key = new StringBuilder();
                for (int j = 0; j < n; j++) {
                    if (j > 0) key.append(" ");
                    key.append(padded.get(i + j));
                }
                String next = padded.get(i + n);
                String k = key.toString().toLowerCase(Locale.US);
                Map<String, Integer> dist = transitions.get(k);
                if (dist == null) { dist = new HashMap<String, Integer>(); transitions.put(k, dist); }
                Integer c = dist.get(next);
                dist.put(next, c == null ? 1 : (c + 1));
            }
        }
        // Also sentence-start contexts
        String first = tokens.get(0).toLowerCase(Locale.US);
        Map<String, Integer> startDist = transitions.get("\u0000start:" + first);
        if (startDist == null) { startDist = new HashMap<String, Integer>(); transitions.put("\u0000start:" + first, startDist); }
        for (int i = 0; i < tokens.size(); i++) {
            String tk = tokens.get(i);
            Integer c = startDist.get(tk);
            startDist.put(tk, c == null ? 1 : c + 1);
        }
    }

    private List<String> tokenize(String text) {
        List<String> out = new ArrayList<String>();
        if (text == null) return out;
        String cleaned = text.replace("\r", " ").replace("\n", " ").trim();
        if (cleaned.isEmpty()) return out;
        for (String p : cleaned.split("\\s+")) if (!p.isEmpty()) out.add(p);
        return out;
    }

    private String normalize(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.US).replaceAll("[^a-z0-9\\s]", " ").replaceAll("\\s+", " ").trim();
    }

    // ================= GENERATION / RECALL =================

    public synchronized String generate(String userInput) {
        String input = userInput == null ? "" : userInput.trim();
        if (input.isEmpty()) return "Say something or teach me something new.";

        String restrictionHit = checkRestrictions(input);
        if (restrictionHit != null) {
            return "I can't respond to that because of a restriction you set: \"" + restrictionHit + "\".";
        }

        // 1) Learned Q&A examples (user's taught answers have highest priority)
        String exampleAnswer = matchExample(input);
        if (exampleAnswer != null) return exampleAnswer;

        // 2) Learned knowledge facts
        String knowledgeAnswer = matchKnowledge(input);
        if (knowledgeAnswer != null) return knowledgeAnswer;

        // 3) Learned free text corpus
        String corpusAnswer = matchCorpus(input);
        if (corpusAnswer != null) return corpusAnswer;

        // 4) Small-talk / model identity meta replies
        String meta = metaReply(input);
        if (meta != null) return meta;

        return "I haven't learned that yet (or I forgot it). Teach me with /train question => answer or /remember fact, or in the Train tab.";
    }

    /** Creative n-gram mixing from learned words (separate from exact memory recall). */
    public synchronized String imagine(String topic) {
        String gen = generateFromInput(topic == null ? "" : topic);
        if (gen != null && !gen.trim().isEmpty()) return gen;
        return "I need to learn more words about that first before I can improvise. Teach me some text first!";
    }

    private String checkRestrictions(String input) {
        String in = normalize(input);
        for (String r : restrictions) {
            String rn = normalize(r);
            if (rn.isEmpty()) continue;
            String keyword = rn;
            if (rn.startsWith("no ")) keyword = rn.substring(3).trim();
            else if (rn.startsWith("never ")) keyword = rn.substring(6).trim();
            else keyword = rn.replaceFirst("^dont\\s+|^don't\\s+", "").trim();
            if (keyword.length() >= 2 && in.contains(keyword)) return r;
        }
        return null;
    }

    private Set<String> contentWords(String normalized) {
        Set<String> s = new HashSet<String>();
        if (normalized.isEmpty()) return s;
        for (String w : normalized.split(" ")) {
            if (isStopWord(w) || w.isEmpty()) continue;
            if (w.length() >= 2 || (w.charAt(0) >= '0' && w.charAt(0) <= '9')) s.add(w);
        }
        return s;
    }

    private Set<String> numbersOf(String normalized) {
        Set<String> nums = new HashSet<String>();
        if (normalized.isEmpty()) return nums;
        for (String w : normalized.split(" ")) {
            if (!w.isEmpty() && w.matches("\\d+")) nums.add(w);
        }
        return nums;
    }

    private String matchExample(String input) {
        String in = normalize(input);
        if (in.isEmpty() || examples.isEmpty()) return null;
        Set<String> inContent = contentWords(in);
        Set<String> inAll = new HashSet<String>(Arrays.asList(in.split(" ")));
        Set<String> inNums = numbersOf(in);

        double bestScore = 0;
        String best = null;
        for (String[] ex : examples) {
            String p = normalize(ex[0]);
            String ans = ex[1];
            double score = 0;
            Set<String> pNums = numbersOf(p);
            boolean numbersConflict = !inNums.isEmpty() && !pNums.containsAll(inNums);
            if (!p.isEmpty() && in.equals(p)) score = 2.0;
            else if (numbersConflict) score = 0; // never confuse question 0 with question 1
            else if (!p.isEmpty() && (in.contains(p) || p.contains(in)) && Math.min(in.length(), p.length()) >= 3) {
                score = 1.0 + 0.4 * (Math.min(in.length(), p.length()) / (double) Math.max(in.length(), p.length()));
            } else if (p.isEmpty()) {
                // General examples with empty prompt: match via answer keywords
                Set<String> ansWords = contentWords(normalize(ans));
                Set<String> inter = new HashSet<String>(inContent);
                inter.retainAll(ansWords);
                if (!inter.isEmpty()) score = 0.4 * ((double) inter.size() / ansWords.size());
            } else {
                Set<String> pContent = contentWords(p);
                Set<String> inter = new HashSet<String>(inContent);
                inter.retainAll(pContent);
                if (!inter.isEmpty()) {
                    score = (double) inter.size() / Math.sqrt(Math.max(1, inContent.size()) * (double) Math.max(1, pContent.size()));
                } else {
                    // fallback for very short prompts like "hi"
                    Set<String> pAll = new HashSet<String>(Arrays.asList(p.split(" ")));
                    Set<String> allInter = new HashSet<String>(inAll);
                    allInter.retainAll(pAll);
                    if (inAll.size() <= 3 && !allInter.isEmpty()) score = 0.6 * allInter.size() / (double) pAll.size();
                }
            }
            if (score > bestScore) { bestScore = score; best = ans; }
        }
        return bestScore >= 0.3 ? best : null;
    }

    private String matchKnowledge(String input) {
        String in = normalize(input);
        if (in.isEmpty() || knowledge.isEmpty()) return null;
        Set<String> inContent = contentWords(in);
        Set<String> inNums = numbersOf(in);

        String best = null, second = null;
        double bestScore = 0, secondScore = 0;
        for (String fact : knowledge) {
            String fn = normalize(fact);
            if (!inNums.isEmpty() && !numbersOf(fn).containsAll(inNums)) continue;
            Set<String> fContent = contentWords(fn);
            Set<String> inter = new HashSet<String>(inContent);
            inter.retainAll(fContent);
            if (inter.isEmpty()) continue;
            double score = (double) inter.size() / Math.sqrt(Math.max(1, inContent.size()) * (double) Math.max(1, fContent.size()));
            // extra weight for matching rare long words
            for (String w : inter) if (w.length() >= 5) score += 0.12;
            if (score > bestScore) { secondScore = bestScore; second = best; bestScore = score; best = fact; }
            else if (score > secondScore) { secondScore = score; second = fact; }
        }
        if (bestScore >= 0.22 && best != null) {
            if (second != null && secondScore >= bestScore * 0.75 && secondScore >= 0.3 && !second.equals(best)) {
                return best + " Also, " + Character.toLowerCase(second.charAt(0)) + second.substring(1);
            }
            return best;
        }
        return null;
    }

    private String matchCorpus(String input) {
        String in = normalize(input);
        if (in.isEmpty() || corpus.isEmpty()) return null;
        Set<String> inContent = contentWords(in);
        if (inContent.isEmpty()) return null;
        Set<String> inNums = numbersOf(in);

        String best = null;
        double bestScore = 0;
        for (String s : corpus) {
            if (!inNums.isEmpty() && !numbersOf(normalize(s)).containsAll(inNums)) continue;
            Set<String> sContent = contentWords(normalize(s));
            Set<String> inter = new HashSet<String>(inContent);
            inter.retainAll(sContent);
            if (inter.isEmpty()) continue;
            double score = (double) inter.size() / Math.sqrt(Math.max(1, inContent.size()) * (double) Math.max(1, sContent.size()));
            if (score > bestScore) { bestScore = score; best = s; }
        }
        if (bestScore >= 0.35 && best != null) return best;
        return null;
    }

    private boolean isStopWord(String w) {
        return w.equals("the") || w.equals("and") || w.equals("for") || w.equals("you") || w.equals("are")
                || w.equals("what") || w.equals("how") || w.equals("why") || w.equals("who") || w.equals("when")
                || w.equals("where") || w.equals("can") || w.equals("tell") || w.equals("me") || w.equals("my")
                || w.equals("is") || w.equals("a") || w.equals("an") || w.equals("in") || w.equals("on") || w.equals("it")
                || w.equals("know") || w.equals("about") || w.equals("do") || w.equals("does") || w.equals("did")
                || w.equals("have") || w.equals("has") || w.equals("please") || w.equals("your") || w.equals("to")
                || w.equals("of") || w.equals("this") || w.equals("that") || w.equals("with") || w.equals("or")
                || w.equals("what's") || w.equals("s") || w.equals("which") || w.equals("are") || w.equals("hows");
    }

    private String metaReply(String input) {
        String in = normalize(input);
        if (in.equals("hello") || in.equals("hi") || in.equals("hey")) return "Hello. I am " + modelName + ", your local model. Teach me or ask me something.";
        if (in.contains("your name") || in.equals("who are you") || in.equals("what are you")) {
            return "I am " + modelName + ", a local AI model on your device. I remember everything you teach me.";
        }
        if (in.contains("what do you know") || in.contains("what have you learned")) {
            int total = getTotalMemoryCount();
            if (total == 0) return "I haven't been taught anything yet. Teach me facts with /remember or examples with /train.";
            StringBuilder sb = new StringBuilder("I remember " + total + " things you taught me (" + knowledge.size() + " facts, "
                    + examples.size() + " Q&A pairs, " + corpus.size() + " text passages).");
            if (!knowledge.isEmpty()) {
                sb.append("\n\nA few facts I know:");
                for (int i = 0; i < Math.min(5, knowledge.size()); i++) sb.append("\n• ").append(knowledge.get(i));
            }
            return sb.toString();
        }
        if (in.contains("what can you do") || in.equals("help")) {
            return "I am " + modelName + ". I remember everything you teach me. Use /train prompt => answer, /remember fact, /forget to choose what to unlearn, or open Train and Create Studio.";
        }
        return null;
    }

    private boolean hasLearnedTopic(String input) {
        Set<String> words = contentWords(normalize(input));
        if (words.isEmpty()) return false;
        Set<String> corpusWords = new HashSet<String>();
        for (String s : corpus) corpusWords.addAll(contentWords(normalize(s)));
        for (String s : knowledge) corpusWords.addAll(contentWords(normalize(s)));
        for (String[] ex : examples) {
            corpusWords.addAll(contentWords(normalize(ex[0])));
            corpusWords.addAll(contentWords(normalize(ex[1])));
        }
        corpusWords.retainAll(words);
        return corpusWords.size() >= 2;
    }

    private String generateFromInput(String input) {
        List<String> inTokens = tokenize(input);
        if (inTokens.isEmpty()) return null;
        String seed1 = inTokens.get(inTokens.size() - 1).toLowerCase(Locale.US);

        List<String> out = new ArrayList<String>();

        String context1 = seed1;
        String context2 = "<s> " + seed1;
        for (int i = 0; i < 40; i++) {
            String next = pickNext(context2, context1);
            if (next == null || "</s>".equals(next)) break;
            if ("<s>".equals(next)) continue;
            out.add(next);
            String last1 = next.toLowerCase(Locale.US);
            context2 = context1 + " " + last1;
            context1 = last1;
            if (out.size() >= 6 && (next.endsWith(".") || next.endsWith("!") || next.endsWith("?"))) break;
        }

        if (out.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (String w : out) { if (sb.length() > 0) sb.append(" "); sb.append(w); }
        String result = sb.toString().trim();
        if (result.isEmpty()) return null;
        result = Character.toUpperCase(result.charAt(0)) + result.substring(1);
        if (!result.endsWith(".") && !result.endsWith("!") && !result.endsWith("?")) result += ".";

        String[] words = result.split("\\s+");
        int contentCount = 0;
        for (String w : words) { String c = normalize(w); if (!c.isEmpty() && !isStopWord(c)) contentCount++; }
        if (words.length < 3 || contentCount < 2) return null;
        return result;
    }

    private String pickNext(String context2, String context1) {
        Map<String, Integer> dist = transitions.get(context2.toLowerCase(Locale.US));
        if (dist == null || dist.isEmpty()) dist = transitions.get(context1.toLowerCase(Locale.US));
        if (dist == null || dist.isEmpty()) dist = transitions.get("<s>");
        if (dist == null || dist.isEmpty()) return null;
        int total = 0;
        for (Integer v : dist.values()) total += v;
        int r = RNG.nextInt(Math.max(1, total));
        for (Map.Entry<String, Integer> e : dist.entrySet()) {
            r -= e.getValue();
            if (r < 0) return e.getKey();
        }
        return null;
    }

    // ================= PERSISTENCE =================

    public synchronized void save() {
        try {
            File dir = modelDir();
            // Main metadata + knowledge + examples + restrictions (NO CAPS — remembers everything)
            JSONObject root = new JSONObject();
            root.put("modelName", modelName);
            root.put("modelId", modelId);
            root.put("trainedSamples", trainedSamples);
            root.put("lastTrained", lastTrained);

            JSONArray kb = new JSONArray();
            for (String k : knowledge) kb.put(k);
            root.put("knowledge", kb);

            JSONArray rs = new JSONArray();
            for (String r : restrictions) rs.put(r);
            root.put("restrictions", rs);

            JSONArray ex = new JSONArray();
            for (String[] p : examples) {
                JSONArray pair = new JSONArray();
                pair.put(p[0]); pair.put(p[1]);
                ex.put(pair);
            }
            root.put("examples", ex);

            File tmp = new File(dir, "state.tmp");
            FileOutputStream fos = new FileOutputStream(tmp);
            fos.write(root.toString().getBytes("UTF-8"));
            fos.flush();
            fos.close();
            File f = stateFile();
            if (f.exists() && !f.delete()) {}
            tmp.renameTo(f);

            // Free text corpus stored line-by-line for fast, unlimited storage
            File ctmp = new File(dir, "corpus.tmp");
            BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(ctmp), "UTF-8"));
            for (String c : corpus) {
                bw.write(c.replace("\n", " ").replace("\r", " "));
                bw.newLine();
            }
            bw.close();
            File cf = corpusFile();
            if (cf.exists()) cf.delete();
            ctmp.renameTo(cf);
        } catch (Exception ignored) {
        }
    }

    public synchronized final void load() {
        knowledge.clear();
        examples.clear();
        corpus.clear();
        restrictions.clear();
        try {
            File dir = modelDir();
            File f = stateFile();
            if (f.exists()) {
                JSONObject root = new JSONObject(readFileText(f));
                modelName = root.optString("modelName", modelName);
                trainedSamples = root.optInt("trainedSamples", 0);
                lastTrained = root.optLong("lastTrained", 0);

                JSONArray kb = root.optJSONArray("knowledge");
                if (kb != null) for (int i = 0; i < kb.length(); i++) { String s = kb.optString(i); if (!s.isEmpty()) knowledge.add(s); }

                JSONArray rs = root.optJSONArray("restrictions");
                if (rs != null) for (int i = 0; i < rs.length(); i++) { String s = rs.optString(i); if (!s.isEmpty()) restrictions.add(s); }

                JSONArray ex = root.optJSONArray("examples");
                if (ex != null) for (int i = 0; i < ex.length(); i++) {
                    JSONArray pair = ex.optJSONArray(i);
                    if (pair != null && pair.length() >= 2) examples.add(new String[]{pair.optString(0), pair.optString(1)});
                }

                // Backward compatibility with v1.x corpus stored inside state.json
                File cf = corpusFile();
                if (!cf.exists()) {
                    JSONArray co = root.optJSONArray("corpus");
                    if (co != null) {
                        for (int i = 0; i < co.length(); i++) {
                            String s = co.optString(i).trim();
                            // avoid migrating seed sentences into user memory
                            boolean isSeed = false;
                            for (String seed : SEED_SENTENCES) if (seed.equals(s)) isSeed = true;
                            if (!isSeed && !s.isEmpty() && !corpus.contains(s)) corpus.add(s);
                        }
                    }
                }
            }
            File cf = corpusFile();
            if (cf.exists()) {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(cf), "UTF-8"));
                String line;
                while ((line = br.readLine()) != null) {
                    String t = line.trim();
                    if (!t.isEmpty() && !corpus.contains(t)) corpus.add(t);
                }
                br.close();
            }
            save();
        } catch (Exception ignored) {
        }
    }

    private static String readFileText(File f) throws Exception {
        BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[8192]; int n;
        while ((n = br.read(buf)) != -1) sb.append(buf, 0, n);
        br.close();
        return sb.toString();
    }
}
