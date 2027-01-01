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

    // Lazily built retrieval index (invalidated whenever memory changes)
    private boolean indexDirty = true;
    private Map<String, Integer> docFreq = new HashMap<String, Integer>();
    private int indexDocCount = 1;
    private List<WeightedStems> exPromptW = new ArrayList<WeightedStems>();
    private List<WeightedStems> factW = new ArrayList<WeightedStems>();
    private List<WeightedStems> corpusW = new ArrayList<WeightedStems>();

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
    private File corpusFile() { return new File(modelDir(), "corpus.txt"); } // legacy pre-1.3.1 format
    private File corpusJsonFile() { return new File(modelDir(), "corpus.json"); }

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
        addExampleInternal(prompt, response);
        lastTrained = System.currentTimeMillis();
        save();
    }

    private void addExampleInternal(String prompt, String response) {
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
        indexDirty = true;
    }

    /**
     * Learns free text, keeping multi-line code blocks and paragraphs intact.
     * Blank lines separate passages. Lines explicitly written as "prompt => answer"
     * or "Q: ... A: ..." become Q&A examples (code containing => is NOT misparsed).
     */
    public synchronized void trainText(String text) {
        if (text == null || text.trim().isEmpty()) return;
        String norm = text.replace("\r\n", "\n").replace("\r", "\n");
        String[] blocks = norm.split("\\n[ \\t]*\\n+");
        for (String block : blocks) {
            String b = block.trim();
            if (b.isEmpty()) continue;
            String[] lines = block.split("\\n", -1);
            StringBuilder buf = new StringBuilder();
            for (String rawLine : lines) {
                String line = rawLine.trim();
                if (line.isEmpty()) continue;
                String[] pair = parsePair(line);
                if (pair != null) {
                    flushTextBuffer(buf);
                    addExampleInternal(pair[0], pair[1]);
                } else {
                    if (buf.length() > 0) buf.append('\n');
                    buf.append(rawLine);
                }
            }
            flushTextBuffer(buf);
        }
        lastTrained = System.currentTimeMillis();
        rebuildModelFromMemory();
        save();
    }

    private void flushTextBuffer(StringBuilder buf) {
        String t = buf.toString().trim();
        buf.setLength(0);
        if (t.isEmpty()) return;
        if (looksLikeCode(t) || t.length() <= 700) {
            addTextToCorpus(t);
            learnTokensIntoModel(t);
            trainedSamples++;
            return;
        }
        // Long prose passage: group sentences into coherent multi-sentence chunks (never tiny fragments)
        String[] sentences = t.split("(?<=[.!?])\\s+");
        StringBuilder chunk = new StringBuilder();
        for (String s : sentences) {
            String st = s.trim();
            if (st.isEmpty()) continue;
            if (chunk.length() > 0 && chunk.length() + st.length() + 1 > 650) {
                addTextToCorpus(chunk.toString());
                learnTokensIntoModel(chunk.toString());
                trainedSamples++;
                chunk.setLength(0);
            }
            if (chunk.length() > 0) chunk.append(' ');
            chunk.append(st);
        }
        if (chunk.length() > 0) {
            String tail = chunk.toString();
            if (corpus.size() > 0 && tail.length() < 60 && !looksLikeCode(tail)) {
                // Merge tiny trailing fragment into previous chunk so nothing is orphaned
                int last = corpus.size() - 1;
                corpus.set(last, corpus.get(last) + " " + tail);
            } else {
                addTextToCorpus(tail);
            }
            learnTokensIntoModel(tail);
            trainedSamples++;
        }
    }

    private boolean looksLikeCode(String t) {
        if (t.contains("\n    ") || t.contains("\n\t")) return true;
        String[] sigs = {"def ", "import ", "from ", "class ", "print(", "return ", "function ", "const ", "let ", "var ",
                "public ", "private ", "#include", "if __name__", "console.log", "System.out", "while ", "for ("};
        for (String sig : sigs) if (t.contains(sig)) return true;
        return (t.contains("{") && t.contains("}")) || t.contains("();");
    }

    private void addTextToCorpus(String st) {
        String clean = st.replace("\r\n", "\n").replace("\r", "\n").trim();
        if (clean.isEmpty()) return;
        if (!corpus.contains(clean)) corpus.add(clean);
        indexDirty = true;
    }

    private boolean isPromptLikeLeftSide(String q) {
        if (q.isEmpty() || q.length() > 200) return false;
        String l = q.toLowerCase(Locale.US);
        if (l.startsWith("const ") || l.startsWith("let ") || l.startsWith("var ") || l.startsWith("def ")
                || l.startsWith("return ") || l.startsWith("print(") || l.startsWith("console.")) return false;
        if (q.indexOf(';') >= 0 || q.indexOf('{') >= 0 || q.indexOf('}') >= 0) return false;
        if (q.contains("=")) return false;
        if (q.endsWith(")")) return false;
        return true;
    }

    private static final java.util.regex.Pattern QA_ANSWER_PAT = java.util.regex.Pattern.compile("(?i)(?:^|\\s)a:");

    private String[] parsePair(String t) {
        String lower = t.toLowerCase(Locale.US);
        if (lower.startsWith("q:")) {
            java.util.regex.Matcher m = QA_ANSWER_PAT.matcher(t);
            while (m.find()) {
                if (m.start() >= 2) {
                    String q = t.substring(2, m.start()).trim();
                    String ans = t.substring(m.end()).trim();
                    if (!q.isEmpty() && !ans.isEmpty()) return new String[]{q, ans};
                    break;
                }
            }
        }
        int arrow = t.indexOf("=>");
        if (arrow > 0) {
            String q = t.substring(0, arrow).trim();
            String ans = t.substring(arrow + 2).trim();
            if (isPromptLikeLeftSide(q) && !ans.isEmpty()) return new String[]{q, ans};
        }
        int tab = t.indexOf("\t");
        if (tab > 0) {
            String q = t.substring(0, tab).trim();
            String ans = t.substring(tab + 1).trim();
            if (isPromptLikeLeftSide(q) && !ans.isEmpty()) return new String[]{q, ans};
        }
        return null;
    }

    public synchronized void addKnowledge(String fact) {
        if (fact == null || fact.trim().isEmpty()) return;
        String f = fact.trim().replace("\r\n", "\n").replace("\r", "\n");
        if (!knowledge.contains(f)) knowledge.add(f);
        learnTokensIntoModel(f);
        trainedSamples++;
        lastTrained = System.currentTimeMillis();
        indexDirty = true;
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
        indexDirty = true;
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
        indexDirty = true;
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

    private static final java.util.regex.Pattern NON_ALNUM = java.util.regex.Pattern.compile("[^a-z0-9\\s]");
    private static final java.util.regex.Pattern MULTI_WS = java.util.regex.Pattern.compile("\\s+");
    private static final java.util.regex.Pattern DIGITS_PAT = java.util.regex.Pattern.compile("\\d+");

    private String normalize(String s) {
        if (s == null) return "";
        String lower = s.toLowerCase(Locale.US).replace('\n', ' ').replace('\r', ' ');
        String clean = NON_ALNUM.matcher(lower).replaceAll(" ");
        return MULTI_WS.matcher(clean).replaceAll(" ").trim();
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

        return unmatchedReply(input);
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

    private boolean isStopWord(String w) {
        return w.equals("the") || w.equals("and") || w.equals("for") || w.equals("you") || w.equals("are")
                || w.equals("what") || w.equals("how") || w.equals("why") || w.equals("who") || w.equals("when")
                || w.equals("where") || w.equals("can") || w.equals("tell") || w.equals("me") || w.equals("my")
                || w.equals("is") || w.equals("a") || w.equals("an") || w.equals("in") || w.equals("on") || w.equals("it")
                || w.equals("know") || w.equals("about") || w.equals("do") || w.equals("does") || w.equals("did")
                || w.equals("have") || w.equals("has") || w.equals("please") || w.equals("your") || w.equals("to")
                || w.equals("of") || w.equals("this") || w.equals("that") || w.equals("with") || w.equals("or")
                || w.equals("s") || w.equals("which") || w.equals("could") || w.equals("would") || w.equals("should")
                || w.equals("will") || w.equals("shall") || w.equals("am") || w.equals("been") || w.equals("being")
                || w.equals("i") || w.equals("we") || w.equals("u");
    }

    // Generic request/scaffolding words: carry little topic identity, so they get low matching weight
    private static final Set<String> GENERIC_STEMS = new HashSet<String>(Arrays.asList(
            "mak", "creat", "writ", "build", "generat", "develop", "implement", "cod", "program", "script",
            "app", "application", "us", "use", "pleas", "giv", "show", "want", "need", "help", "exampl",
            "simpl", "basic", "new", "good", "way", "design", "produc", "construct", "let"
    ));

    // Language names: relevant context, but mentioning a language alone must not satisfy a specific coding task
    private static final Set<String> LANGUAGE_STEMS = new HashSet<String>(Arrays.asList(
            "python", "java", "javascript", "typescript", "js", "ts", "cpp", "c", "csharp", "kotlin", "swift",
            "rust", "go", "golang", "ruby", "php", "html", "css", "sql", "bash", "shell", "lua", "perl", "r"
    ));

    private static final Set<String> CODE_NOISE_STEMS = new HashSet<String>(Arrays.asList(
            "import", "def", "return", "print", "class", "public", "private", "static", "void", "function",
            "var", "let", "const", "int", "str", "float", "double", "char", "bool", "boolean", "else", "elif",
            "range", "len", "self", "includ", "namespac", "std", "system", "out", "true", "false", "null",
            "none", "try", "except", "catch", "finally", "pass", "arg", "args", "param", "string"
    ));

    private static final Set<String> CREATE_VERB_WORDS = new HashSet<String>(Arrays.asList(
            "make", "create", "write", "build", "generate", "develop", "implement", "code", "program", "design", "produce"
    ));

    private static final Set<String> ARTIFACT_WORDS = new HashSet<String>(Arrays.asList(
            "game", "games", "calculator", "app", "apps", "application", "website", "site", "bot", "script",
            "program", "code", "function", "gui", "software", "tool", "page", "api", "system"
    ));

    /** Conservative stemmer so guessing≈guess, games≈game, writing≈write, sorting≈sort. */
    private String canon(String w) {
        int len = w.length();
        if (len <= 3) return w.equals("use") ? "us" : w;
        if (w.endsWith("ies") && len >= 5) {
            w = w.substring(0, len - 3) + "y";
        } else if (w.endsWith("ing") && len >= 6) {
            w = undouble(w.substring(0, len - 3));
        } else if (w.endsWith("ed") && len >= 5) {
            w = undouble(w.substring(0, len - 2));
        } else if (w.endsWith("es") && len >= 5 && (w.endsWith("ches") || w.endsWith("shes") || w.endsWith("ses") || w.endsWith("xes") || w.endsWith("zes"))) {
            w = w.substring(0, len - 2);
        } else if (w.endsWith("s") && !w.endsWith("ss") && !w.endsWith("us") && !w.endsWith("is") && len >= 4) {
            w = w.substring(0, len - 1);
        }
        int l2 = w.length();
        if (l2 >= 4 && w.endsWith("e") && !w.endsWith("ee")) w = w.substring(0, l2 - 1);
        return w;
    }

    private String undouble(String w) {
        if (w.length() < 4) return w;
        char c = w.charAt(w.length() - 1);
        if (c == w.charAt(w.length() - 2) && "bdfgmnprt".indexOf(c) >= 0) return w.substring(0, w.length() - 1);
        return w;
    }

    private boolean stemsMatch(String a, String b) {
        if (a.equals(b)) return true;
        int la = a.length(), lb = b.length();
        if (la < 5 || lb < 5) return false;
        String shorter = la < lb ? a : b;
        String longer = la < lb ? b : a;
        if (shorter.length() < 0.7 * longer.length()) return false;
        return longer.startsWith(shorter);
    }

    private boolean containsStem(Collection<String> set, String target) {
        if (set.contains(target)) return true;
        for (String s : set) if (stemsMatch(s, target)) return true;
        return false;
    }

    private Set<String> contentStems(String norm) {
        Set<String> out = new HashSet<String>();
        if (norm == null || norm.isEmpty()) return out;
        for (String w : norm.split(" ")) {
            if (w.isEmpty() || isStopWord(w)) continue;
            String st = canon(w);
            if (st.length() < 2 && !(st.charAt(0) >= '0' && st.charAt(0) <= '9')) continue;
            out.add(st);
        }
        return out;
    }

    /** Build the IDF-weighted retrieval index once per memory change so chat replies stay instant. */
    private void ensureIndex() {
        if (!indexDirty) return;
        docFreq = new HashMap<String, Integer>();
        indexDocCount = Math.max(4, knowledge.size() + corpus.size() + examples.size());
        List<Set<String>> allDocStems = new ArrayList<Set<String>>();
        for (String[] ex : examples) allDocStems.add(contentStems(normalize(ex[0])));
        for (String f : knowledge) allDocStems.add(contentStems(normalize(f)));
        for (String c : corpus) allDocStems.add(contentStems(normalize(c)));
        for (Set<String> stems : allDocStems) {
            for (String st : stems) {
                Integer d = docFreq.get(st);
                docFreq.put(st, d == null ? 1 : d + 1);
            }
        }
        exPromptW = new ArrayList<WeightedStems>(examples.size());
        for (String[] ex : examples) exPromptW.add(stemWeights(normalize(ex[0])));
        factW = new ArrayList<WeightedStems>(knowledge.size());
        for (String f : knowledge) factW.add(stemWeights(normalize(f)));
        corpusW = new ArrayList<WeightedStems>(corpus.size());
        for (String c : corpus) corpusW.add(stemWeights(normalize(c)));
        indexDirty = false;
    }

    private static class WeightedStems {
        final String[] stems;
        final double[] weights;
        final double sum;
        final int specificCount;
        WeightedStems(String[] s, double[] w, double sum, int sc) {
            stems = s; weights = w; this.sum = sum; specificCount = sc;
        }
    }

    private WeightedStems stemWeights(String norm) {
        if (norm == null || norm.isEmpty()) return new WeightedStems(new String[0], new double[0], 0, 0);
        Set<String> uniq = new HashSet<String>();
        String[] parts = norm.split(" ");
        for (String w : parts) {
            if (w.isEmpty() || isStopWord(w)) continue;
            String st = canon(w);
            if (st.length() < 2 && !(st.charAt(0) >= '0' && st.charAt(0) <= '9')) continue;
            uniq.add(st);
        }
        int nSt = uniq.size();
        String[] stems = new String[nSt];
        double[] weights = new double[nSt];
        double n = Math.max(4, indexDocCount);
        double logBase = Math.log(n + 1.0);
        int idx = 0, specCount = 0;
        double sum = 0;
        for (String st : uniq) {
            double base = 0.8 + 0.18 * Math.min(st.length(), 10);
            boolean gen = GENERIC_STEMS.contains(st);
            if (gen) base *= 0.25;
            else if (st.length() >= 3) specCount++;
            Integer dfObj = docFreq.get(st);
            int df = dfObj == null ? 0 : dfObj;
            double ratio = logBase > 0 ? (Math.log((n + 1.0) / (df + 1.0)) / logBase) : 1.0;
            double idfMult = 0.6 + 0.4 * Math.max(0, Math.min(1, ratio));
            double w = base * idfMult;
            stems[idx] = st;
            weights[idx] = w;
            sum += w;
            idx++;
        }
        return new WeightedStems(stems, weights, sum, specCount);
    }

    private static class MatchStats {
        double interW, sumIn, sumP, covP, covQ, cosine, f1;
        int specificMatched, nonLangSpecificMatched;
    }

    private MatchStats computeMatch(WeightedStems a, WeightedStems b) {
        MatchStats ms = new MatchStats();
        ms.sumIn = a.sum;
        ms.sumP = b.sum;
        if (a.sum == 0 || b.sum == 0) return ms;
        boolean[] used = new boolean[b.stems.length];
        for (int i = 0; i < a.stems.length; i++) {
            String sa = a.stems[i];
            int found = -1;
            for (int j = 0; j < b.stems.length; j++) {
                if (!used[j] && b.stems[j].equals(sa)) { found = j; break; }
            }
            if (found < 0 && sa.length() >= 5) {
                for (int j = 0; j < b.stems.length; j++) {
                    if (!used[j] && b.stems[j].length() >= 5 && stemsMatch(sa, b.stems[j])) { found = j; break; }
                }
            }
            if (found >= 0) {
                used[found] = true;
                double wb = b.weights[found], wa = a.weights[i];
                ms.interW += wa < wb ? wa : wb;
                String sb = b.stems[found];
                if (!GENERIC_STEMS.contains(sb) && sb.length() >= 3) {
                    ms.specificMatched++;
                    if (!LANGUAGE_STEMS.contains(sb)) ms.nonLangSpecificMatched++;
                }
            }
        }
        ms.covP = ms.interW / ms.sumP;
        ms.covQ = ms.interW / ms.sumIn;
        ms.cosine = ms.interW / Math.sqrt(ms.sumIn * ms.sumP);
        ms.f1 = (ms.covP + ms.covQ) > 0 ? (2 * ms.covP * ms.covQ / (ms.covP + ms.covQ)) : 0;
        return ms;
    }

    private Set<String> numbersOf(String normalized) {
        Set<String> nums = new HashSet<String>();
        if (normalized.isEmpty()) return nums;
        for (String w : normalized.split(" ")) {
            if (!w.isEmpty() && DIGITS_PAT.matcher(w).matches()) nums.add(w);
        }
        return nums;
    }

    /** Short-circuit check without building sets per candidate; only called when query has numbers. */
    private boolean numbersContainAll(String norm, Set<String> required) {
        Set<String> found = new HashSet<String>();
        for (String w : norm.split(" ")) {
            if (required.contains(w)) found.add(w);
        }
        return found.containsAll(required);
    }

    private boolean isCreationRequest(String in) {
        boolean verb = false, art = false;
        for (String w : in.split(" ")) {
            if (CREATE_VERB_WORDS.contains(w)) verb = true;
            if (ARTIFACT_WORDS.contains(w)) art = true;
        }
        return verb && art;
    }

    private Set<String> specificAnswerStems(String ans) {
        Set<String> out = new HashSet<String>();
        String norm = normalize(ans);
        if (norm.isEmpty()) return out;
        for (String w : norm.split(" ")) {
            if (w.isEmpty() || isStopWord(w)) continue;
            String st = canon(w);
            if (st.length() < 3 || GENERIC_STEMS.contains(st) || CODE_NOISE_STEMS.contains(st)) continue;
            out.add(st);
        }
        return out;
    }

    private String matchExample(String input) {
        String in = normalize(input);
        if (in.isEmpty() || examples.isEmpty()) return null;
        ensureIndex();
        Set<String> inNums = numbersOf(in);
        WeightedStems inW = stemWeights(in);
        int inSpecCount = inW.specificCount;

        String best = null;
        double bestScore = 0;

        // Iterate newest-first so re-teaching the same prompt returns your newest answer on ties
        for (int i = examples.size() - 1; i >= 0; i--) {
            String[] ex = examples.get(i);
            String pRaw = ex[0] == null ? "" : ex[0];
            String ans = ex[1];
            String p = normalize(pRaw);
            if (!inNums.isEmpty() && !numbersContainAll(p, inNums)) continue; // never confuse numbered questions

            double score = 0;
            if (!p.isEmpty()) {
                if (in.equals(p)) {
                    score = 1.0;
                } else {
                    WeightedStems pW = (i < exPromptW.size()) ? exPromptW.get(i) : stemWeights(p);
                    MatchStats ms = computeMatch(inW, pW);
                    if (ms.sumIn > 0 && ms.sumP > 0) {
                        int specP = pW.specificCount;
                        if (specP == 0) {
                            // Short function-word prompts ("hi", "good morning"): require tight overlap of all words
                            Set<String> pAll = new HashSet<String>(Arrays.asList(p.split(" ")));
                            Set<String> inAll = new HashSet<String>(Arrays.asList(in.split(" ")));
                            Set<String> inter = new HashSet<String>(inAll);
                            inter.retainAll(pAll);
                            double j = (double) inter.size() / Math.max(1, (inAll.size() + pAll.size() - inter.size()));
                            if (j >= 0.6) score = 0.65 + 0.2 * j;
                            else if (inAll.size() <= 4 && pAll.size() <= 3 && inAll.containsAll(pAll)) score = 0.72;
                        } else if (ms.covP >= 0.60 && ms.covQ >= 0.60 && ms.f1 >= 0.64
                                && (ms.specificMatched >= 1 || inSpecCount == 0)) {
                            // Strong paraphrase of the same question
                            score = 0.70 + 0.28 * ms.f1;
                        } else if (ms.specificMatched >= 2 && ms.covQ >= 0.80 && ms.covP >= 0.35 && ms.f1 >= 0.50) {
                            // Focused query naming the specific subject of this example (>=2 specific words, not just a language name)
                            score = 0.64 + 0.20 * ms.f1;
                        }
                    }
                }
            } else {
                // General (empty-prompt) examples: only match distinctive non-code keywords from the answer
                Set<String> ansSpec = specificAnswerStems(ans);
                if (!ansSpec.isEmpty()) {
                    int hits = 0;
                    double hitW = 0, qW = 0;
                    for (int k = 0; k < inW.stems.length; k++) {
                        String ks = inW.stems[k];
                        if (GENERIC_STEMS.contains(ks)) continue;
                        qW += inW.weights[k];
                        if (containsStem(ansSpec, ks)) { hits++; hitW += inW.weights[k]; }
                    }
                    if (hits >= 2 && qW > 0 && hitW / qW >= 0.6) score = 0.40 + 0.15 * (hitW / qW);
                }
            }
            if (score > bestScore + 1e-9) { bestScore = score; best = ans; }
        }
        return bestScore > 0 ? best : null;
    }

    /** True when a statement's leading content word is one of the query's non-generic subject words. */
    private boolean startsWithAnyStem(String normFact, WeightedStems queryW) {
        String[] words = normFact.split(" ");
        int checked = 0;
        for (String w : words) {
            if (w.isEmpty() || isStopWord(w)) continue;
            String st = canon(w);
            if (checked == 0 && !GENERIC_STEMS.contains(st) && st.length() >= 3) {
                for (String qs : queryW.stems) if (!GENERIC_STEMS.contains(qs) && stemsMatch(st, qs)) return true;
                return false;
            }
            checked++;
            if (checked > 2) return false;
        }
        return false;
    }

    private String matchKnowledge(String input) {
        String in = normalize(input);
        if (in.isEmpty() || knowledge.isEmpty()) return null;
        ensureIndex();
        Set<String> inNums = numbersOf(in);
        WeightedStems inW = stemWeights(in);
        int inSpecCount = inW.specificCount;
        boolean task = isCreationRequest(in);

        String best = null, second = null;
        double bestScore = 0, secondScore = 0;
        for (int i = 0; i < knowledge.size(); i++) {
            String fact = knowledge.get(i);
            String fn = normalize(fact);
            if (!inNums.isEmpty() && !numbersContainAll(fn, inNums)) continue;
            WeightedStems fW = i < factW.size() ? factW.get(i) : stemWeights(fn);
            MatchStats ms = computeMatch(inW, fW);
            if (ms.specificMatched < 1 || ms.interW == 0) continue;

            if (task) {
                // For "make/write a X in python" requests, a fact about python in general is NOT an answer —
                // it must actually cover non-language subject words of the requested task (e.g. sort, list, calculator).
                if (ms.nonLangSpecificMatched < 1 || ms.covQ < 0.35 || ms.cosine < 0.25) continue;
            } else {
                if (ms.covQ < 0.45 || ms.cosine < 0.30) continue;
            }
            double score = ms.cosine + 0.15 * ms.covQ;
            if (!task && inSpecCount <= 3 && startsWithAnyStem(fn, inW)) score += 0.35;
            if (score > bestScore + 1e-9) { secondScore = bestScore; second = best; bestScore = score; best = fact; }
            else if (score > secondScore + 1e-9) { secondScore = score; second = fact; }
        }
        if (best == null) return null;
        if (!task && inSpecCount >= 2 && second != null && secondScore >= bestScore * 0.8 && secondScore >= 0.65 && !second.equals(best)) {
            String bNorm = normalize(best), sNorm = normalize(second);
            if (!bNorm.contains(sNorm) && !sNorm.contains(bNorm)) {
                return best + "\nAlso: " + (Character.isLowerCase(second.charAt(0)) ? Character.toUpperCase(second.charAt(0)) + second.substring(1) : second);
            }
        }
        return best;
    }

    private String matchCorpus(String input) {
        String in = normalize(input);
        if (in.isEmpty() || corpus.isEmpty()) return null;
        ensureIndex();
        Set<String> inNums = numbersOf(in);
        WeightedStems inW = stemWeights(in);
        int inSpecCount = inW.specificCount;
        boolean task = isCreationRequest(in);

        String best = null;
        double bestScore = 0;
        for (int i = 0; i < corpus.size(); i++) {
            String s = corpus.get(i);
            String sn = normalize(s);
            if (!inNums.isEmpty() && !numbersContainAll(sn, inNums)) continue;
            WeightedStems sW = i < corpusW.size() ? corpusW.get(i) : stemWeights(sn);
            MatchStats ms = computeMatch(inW, sW);
            if (ms.specificMatched < 1 || ms.interW == 0) continue;
            if (task) {
                if (ms.nonLangSpecificMatched < 1 || ms.covQ < 0.35 || ms.cosine < 0.28) continue;
            } else {
                if (ms.covQ < 0.50 || ms.cosine < 0.34) continue;
            }
            double score = ms.cosine + 0.1 * ms.covQ;
            if (!task && inSpecCount <= 3 && startsWithAnyStem(sn, inW)) score += 0.3;
            if (score > bestScore + 1e-9) { bestScore = score; best = s; }
        }
        if (best != null && best.length() > 4000) best = best.substring(0, 4000) + "\n…";
        return best;
    }

    private String unmatchedReply(String input) {
        ensureIndex();
        String in = normalize(input);
        WeightedStems inW = stemWeights(in);
        List<String> related = new ArrayList<String>();
        for (int i = examples.size() - 1; i >= 0 && related.size() < 3; i--) {
            String rawP = examples.get(i)[0];
            String p = normalize(rawP);
            if (p.isEmpty()) continue;
            WeightedStems pW = i < exPromptW.size() ? exPromptW.get(i) : stemWeights(p);
            MatchStats ms = computeMatch(inW, pW);
            if (ms.interW > 0 && ms.covQ >= 0.25) {
                String label = rawP.replace('\n', ' ').trim();
                if (!related.contains(label)) related.add(label);
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("I haven't been taught that specific request yet, so I won't reuse an answer I learned for a different question.");
        if (!related.isEmpty()) {
            sb.append("\n\nRelated examples you already taught me:\n");
            for (String r : related) {
                String one = r.length() > 70 ? r.substring(0, 70) + "…" : r;
                sb.append("• ").append(one).append("\n");
            }
            sb.append("\nAsk for one of those, or teach me this new one below.");
        }
        String q = input.length() > 80 ? input.substring(0, 80) : input;
        sb.append("\n\nTeach me directly:\n• Long-press this message → Teach correct answer (paste/type the right answer)\n• Or type: /train ").append(q).append(" => <your answer>");
        return sb.toString();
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

            // Free text corpus stored as a JSON array so multi-line code blocks keep their formatting
            File ctmp = new File(dir, "corpus.tmp");
            BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(ctmp), "UTF-8"));
            bw.write("[");
            for (int i = 0; i < corpus.size(); i++) {
                if (i > 0) bw.write(",");
                bw.write(JSONObject.quote(corpus.get(i)));
            }
            bw.write("]");
            bw.close();
            File cf = corpusJsonFile();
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
        indexDirty = true;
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
                File cfJson = corpusJsonFile();
                File cfTxt = corpusFile();
                if (!cfJson.exists() && !cfTxt.exists()) {
                    JSONArray co = root.optJSONArray("corpus");
                    if (co != null) {
                        for (int i = 0; i < co.length(); i++) {
                            String s = co.optString(i).trim();
                            boolean isSeed = false;
                            for (String seed : SEED_SENTENCES) if (seed.equals(s)) isSeed = true;
                            if (!isSeed && !s.isEmpty() && !corpus.contains(s)) corpus.add(s);
                        }
                    }
                }
            }
            File cfJson = corpusJsonFile();
            if (cfJson.exists()) {
                String raw = readFileText(cfJson);
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    String t = arr.optString(i, "").trim();
                    if (!t.isEmpty() && !corpus.contains(t)) corpus.add(t);
                }
            } else {
                // Migrate legacy line-by-line corpus.txt once; next save() writes corpus.json
                File cfTxt = corpusFile();
                if (cfTxt.exists()) {
                    BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(cfTxt), "UTF-8"));
                    String line;
                    while ((line = br.readLine()) != null) {
                        String t = line.trim();
                        if (!t.isEmpty() && !corpus.contains(t)) corpus.add(t);
                    }
                    br.close();
                }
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
