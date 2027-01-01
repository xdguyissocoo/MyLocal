package com.mylocal.ai;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.util.*;

/**
 * A real on-device trainable language model.
 * - Starts with minimal English seed (greetings/basic words).
 * - Learns from user training: prompt->response pairs, facts, and free text.
 * - Uses a token n-gram transition model + learned example memory + knowledge base.
 * - Persists all learned state to internal storage. No network, no external model.
 */
public class LocalModelEngine {
    private static final int MAX_NGRAM = 3;
    private static final int MAX_GEN_TOKENS = 80;
    private static final Random RNG = new Random();

    private final Context ctx;
    private String modelName = "MyModel";
    private String modelId = "default";

    // ngram transitions: "w1 w2" -> list of next tokens (weighted by frequency via repetition)
    private final Map<String, List<String>> transitions = new HashMap<String, List<String>>();
    // learned prompt-response examples
    private final List<String[]> examples = new ArrayList<String[]>();
    // knowledge facts the user taught
    private final List<String> knowledge = new ArrayList<String>();
    // raw sentences/text the model has learned (for retrieval + generation)
    private final List<String> corpus = new ArrayList<String>();
    // restrictions/rules (things the model should refuse or follow)
    private final List<String> restrictions = new ArrayList<String>();
    // vocabulary / known words
    private final Set<String> vocab = new LinkedHashSet<String>();
    // training stats
    private int trainedSamples = 0;
    private long lastTrained = 0;

    public LocalModelEngine(Context ctx, String modelId) {
        this.ctx = ctx.getApplicationContext();
        this.modelId = safeId(modelId);
        load();
        if (vocab.isEmpty()) {
            seedMinimalEnglish();
            save();
        }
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

    public synchronized String getModelName() { return modelName; }
    public synchronized void setModelName(String name) {
        if (name != null && !name.trim().isEmpty()) { modelName = name.trim(); save(); }
    }
    public synchronized String getModelId() { return modelId; }
    public synchronized int getTrainedSamples() { return trainedSamples; }
    public synchronized int getVocabSize() { return vocab.size(); }
    public synchronized int getKnowledgeCount() { return knowledge.size(); }
    public synchronized int getRestrictionCount() { return restrictions.size(); }
    public synchronized List<String> getKnowledge() { return new ArrayList<String>(knowledge); }
    public synchronized List<String> getRestrictions() { return new ArrayList<String>(restrictions); }
    public synchronized List<String[]> getExamples() { return new ArrayList<String[]>(examples); }
    public synchronized boolean removeExample(int index) {
        if (index < 0 || index >= examples.size()) return false;
        examples.remove(index);
        save();
        return true;
    }

    private void seedMinimalEnglish() {
        // Minimal English seed so the model has basic tokens and grammar, not world knowledge.
        String[] seeds = new String[] {
            "Hello. I am a local AI model.",
            "I learn from what you teach me.",
            "Please teach me about this.",
            "I do not know that yet. Please teach me.",
            "Thank you. You are welcome.",
            "Yes, I can learn that.",
            "What is your name? Tell me your name.",
            "You can train me with examples."
        };
        for (String s : seeds) { learnTextInternal(s); }
        // Keep only natural language transitions from seeds (skip seed corpus retrieval so unknown answers stay honest)
        corpus.clear();
        trainedSamples = 0;
    }

    public synchronized void resetModel() {
        transitions.clear();
        examples.clear();
        knowledge.clear();
        corpus.clear();
        restrictions.clear();
        vocab.clear();
        trainedSamples = 0;
        lastTrained = 0;
        seedMinimalEnglish();
        save();
    }

    public synchronized void trainExample(String prompt, String response) {
        if (response == null || response.trim().isEmpty()) return;
        String p = prompt == null ? "" : prompt.trim();
        String r = response.trim();
        examples.add(new String[]{p, r});
        learnTextInternal(p);
        learnTextInternal(r);
        trainedSamples++;
        lastTrained = System.currentTimeMillis();
        save();
    }

    public synchronized void trainText(String text) {
        if (text == null || text.trim().isEmpty()) return;
        // Split into line pairs or sentences as training material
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
                    learnTextInternal(st);
                    trainedSamples++;
                }
            }
        }
        lastTrained = System.currentTimeMillis();
        save();
    }

    private String[] parsePair(String t) {
        String lower = t.toLowerCase();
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
        String f = fact.trim();
        if (!knowledge.contains(f)) {
            knowledge.add(f);
            learnTextInternal(f);
            trainedSamples++;
            lastTrained = System.currentTimeMillis();
            save();
        }
    }

    public synchronized boolean removeKnowledge(int index) {
        if (index < 0 || index >= knowledge.size()) return false;
        knowledge.remove(index);
        save();
        return true;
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

    private void learnTextInternal(String text) {
        List<String> tokens = tokenize(text);
        if (tokens.isEmpty()) return;
        String t = text.trim();
        if (!t.isEmpty()) {
            corpus.add(t);
            if (corpus.size() > 2000) corpus.remove(0);
        }
        for (String tk : tokens) vocab.add(tk);
        // build n-gram transitions up to MAX_NGRAM
        List<String> padded = new ArrayList<String>();
        padded.add("<s>");
        padded.addAll(tokens);
        padded.add("</s>");
        for (int n = 1; n <= MAX_NGRAM; n++) {
            for (int i = 0; i + n < padded.size(); i++) {
                StringBuilder key = new StringBuilder();
                for (int j = 0; j < n; j++) {
                    if (j > 0) key.append(" ");
                    key.append(padded.get(i + j));
                }
                String next = padded.get(i + n);
                String k = key.toString().toLowerCase();
                List<String> list = transitions.get(k);
                if (list == null) { list = new ArrayList<String>(); transitions.put(k, list); }
                list.add(next);
                // cap list size to avoid unbounded growth, keep random sample
                if (list.size() > 200) {
                    List<String> trimmed = new ArrayList<String>(200);
                    for (int ti = 0; ti < 200; ti++) trimmed.add(list.get(RNG.nextInt(list.size())));
                    transitions.put(k, trimmed);
                }
            }
        }
    }

    private List<String> tokenize(String text) {
        List<String> out = new ArrayList<String>();
        if (text == null) return out;
        // keep basic punctuation attached lightly by splitting on whitespace
        String cleaned = text.replace("\r", " ").replace("\n", " ").trim();
        if (cleaned.isEmpty()) return out;
        String[] parts = cleaned.split("\\s+");
        for (String p : parts) {
            String t = p.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private String normalize(String s) {
        if (s == null) return "";
        return s.toLowerCase().replaceAll("[^a-z0-9\\s]", " ").replaceAll("\\s+", " ").trim();
    }

    public synchronized String generate(String userInput) {
        String input = userInput == null ? "" : userInput.trim();
        if (input.isEmpty()) return "Say something and I will try to answer. You can also train me in the Train tab.";

        // restriction check
        String restrictionHit = checkRestrictions(input);
        if (restrictionHit != null) {
            return "I can't follow that because of a restriction you set: \"" + restrictionHit + "\".";
        }

        // 1) best learned example match
        String exampleAnswer = matchExample(input);
        if (exampleAnswer != null) return exampleAnswer;

        // 2) knowledge retrieval
        String knowledgeAnswer = matchKnowledge(input);
        if (knowledgeAnswer != null) return knowledgeAnswer;

        // 3) small-talk / meta patterns (only if known)
        String meta = metaReply(input);
        if (meta != null) return meta;

        // 4) retrieve learned sentence from corpus
        String corpusAnswer = matchCorpus(input);
        if (corpusAnswer != null) return corpusAnswer;

        // 5) generative n-gram response seeded from input (only if topic was actually trained)
        if (trainedSamples > 0 && hasLearnedTopic(input)) {
            String gen = generateFromInput(input);
            if (gen != null && !gen.trim().isEmpty()) return gen;
        }

        return "I don't know that yet. I am a local model that learns from you. Teach me this in the Train tab (add an example or knowledge).";
    }

    private String checkRestrictions(String input) {
        String in = normalize(input);
        for (String r : restrictions) {
            String rn = normalize(r);
            if (rn.isEmpty()) continue;
            // restriction format: "no <topic>" or "never <topic>" or plain keyword
            String keyword = rn;
            if (rn.startsWith("no ")) keyword = rn.substring(3).trim();
            else if (rn.startsWith("never ")) keyword = rn.substring(6).trim();
            else if (rn.startsWith("dont ") || rn.startsWith("don't ")) keyword = rn.replaceFirst("^dont\\s+|^don't\\s+", "").trim();
            if (keyword.length() >= 2 && in.contains(keyword)) {
                return r;
            }
        }
        return null;
    }

    private String matchExample(String input) {
        String in = normalize(input);
        if (in.isEmpty()) return null;
        Set<String> inSet = new HashSet<String>(Arrays.asList(in.split(" ")));
        double bestScore = 0;
        String best = null;
        for (String[] ex : examples) {
            String p = normalize(ex[0]);
            String r = ex[1];
            if (p.isEmpty()) continue;
            double score;
            if (in.equals(p)) score = 1.0;
            else if (in.contains(p) || p.contains(in)) score = 0.9;
            else score = jaccard(inSet, new HashSet<String>(Arrays.asList(p.split(" "))));
            // small boost if input starts the same
            if (p.length() > 0 && in.length() > 0) {
                String[] pw = p.split(" ");
                String[] iw = in.split(" ");
                int commonPrefix = 0;
                for (int i = 0; i < pw.length && i < iw.length; i++) {
                    if (pw[i].equals(iw[i])) commonPrefix++; else break;
                }
                score += commonPrefix * 0.03;
            }
            if (score > bestScore) { bestScore = score; best = r; }
        }
        // threshold: need some similarity
        if (bestScore >= 0.35) return best;
        return null;
    }

    private String matchKnowledge(String input) {
        String in = normalize(input);
        if (in.isEmpty() || knowledge.isEmpty()) return null;
        Set<String> inSet = new HashSet<String>(Arrays.asList(in.split(" ")));
        String best = null;
        double bestScore = 0;
        for (String fact : knowledge) {
            String fn = normalize(fact);
            double score = jaccard(inSet, new HashSet<String>(Arrays.asList(fn.split(" "))));
            // direct containment boost
            for (String w : inSet) {
                if (w.length() >= 4 && fn.contains(w)) score += 0.05;
            }
            if (score > bestScore) { bestScore = score; best = fact; }
        }
        if (bestScore >= 0.18) {
            return best;
        }
        // if user asks a question and we have knowledge, sometimes surface closest fact
        if ((in.startsWith("what") || in.startsWith("who") || in.startsWith("where") || in.startsWith("how") || in.startsWith("when") || in.startsWith("why"))
                && bestScore >= 0.10 && best != null) {
            return best;
        }
        return null;
    }

    private String matchCorpus(String input) {
        String in = normalize(input);
        if (in.isEmpty() || corpus.isEmpty()) return null;
        Set<String> inSet = new HashSet<String>(Arrays.asList(in.split(" ")));
        // filter stopwords for matching
        Set<String> filtered = new HashSet<String>();
        for (String w : inSet) if (!isStopWord(w) && w.length() > 2) filtered.add(w);
        if (filtered.isEmpty()) return null;

        String best = null;
        double bestScore = 0;
        for (String s : corpus) {
            String sn = normalize(s);
            Set<String> sSet = new HashSet<String>(Arrays.asList(sn.split(" ")));
            Set<String> sFiltered = new HashSet<String>();
            for (String w : sSet) if (!isStopWord(w) && w.length() > 2) sFiltered.add(w);
            if (sFiltered.isEmpty()) continue;
            Set<String> inter = new HashSet<String>(filtered);
            inter.retainAll(sFiltered);
            if (inter.isEmpty()) continue;
            double score = (double) inter.size() / (double) Math.max(1, Math.min(filtered.size(), sFiltered.size()));
            if (score > bestScore) { bestScore = score; best = s; }
        }
        if (bestScore >= 0.4 && best != null) return best;
        return null;
    }

    private boolean isStopWord(String w) {
        return w.equals("the") || w.equals("and") || w.equals("for") || w.equals("you") || w.equals("are")
                || w.equals("what") || w.equals("how") || w.equals("why") || w.equals("who") || w.equals("when")
                || w.equals("where") || w.equals("can") || w.equals("tell") || w.equals("me") || w.equals("my")
                || w.equals("is") || w.equals("a") || w.equals("an") || w.equals("in") || w.equals("on") || w.equals("it")
                || w.equals("know") || w.equals("about") || w.equals("do") || w.equals("does") || w.equals("did")
                || w.equals("have") || w.equals("has") || w.equals("please") || w.equals("your") || w.equals("to")
                || w.equals("of") || w.equals("this") || w.equals("that") || w.equals("with") || w.equals("or");
    }

    private String metaReply(String input) {
        String in = normalize(input);
        if (in.equals("hello") || in.equals("hi") || in.equals("hey")) return "Hello. I am " + modelName + ", your local model. Teach me or ask me something.";
        if (in.contains("your name") || in.equals("who are you") || in.equals("what are you")) {
            return "I am " + modelName + ", a local AI model running on your device. I learn only from what you teach me.";
        }
        if (in.contains("what can you do") || in.contains("help")) {
            return "I can chat using what I have learned. Train me with examples, facts, or text in the Train tab. You can also add or remove restrictions and knowledge.";
        }
        if (in.contains("how do i train") || in.contains("how to train")) {
            return "Open Train: add a prompt/response example, add knowledge facts, or paste text for me to learn. I save everything on your device.";
        }
        return null;
    }

    private double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        Set<String> inter = new HashSet<String>(a);
        inter.retainAll(b);
        Set<String> union = new HashSet<String>(a);
        union.addAll(b);
        if (union.isEmpty()) return 0;
        return (double) inter.size() / (double) union.size();
    }

    private boolean hasLearnedTopic(String input) {
        String in = normalize(input);
        if (in.isEmpty()) return false;
        for (String w : in.split(" ")) {
            if (w.length() < 3 || isStopWord(w)) continue;
            for (String s : corpus) if (normalize(s).contains(w)) return true;
            for (String[] ex : examples) if (normalize(ex[0] + " " + ex[1]).contains(w)) return true;
            for (String k : knowledge) if (normalize(k).contains(w)) return true;
        }
        return false;
    }

    private String generateFromInput(String input) {
        List<String> inTokens = tokenize(input);
        if (inTokens.isEmpty()) return null;
        // seed with last 1-2 tokens of input, or <s>
        String seed1 = inTokens.get(Math.max(0, inTokens.size() - 1)).toLowerCase();
        String seed2 = inTokens.size() >= 2 ? inTokens.get(inTokens.size() - 2).toLowerCase() + " " + seed1 : "<s> " + seed1;

        List<String> out = new ArrayList<String>();
        // sometimes echo a relevant learned word to stay on topic
        String topic = pickKnownTopicWord(inTokens);
        if (topic != null && !topic.equals("<s>") && !topic.equals("</s>")) out.add(topic);

        String context2 = seed2;
        String context1 = seed1;
        for (int i = 0; i < MAX_GEN_TOKENS; i++) {
            String next = pickNext(context2, context1);
            if (next == null) break;
            if ("</s>".equals(next)) break;
            if ("<s>".equals(next)) continue;
            out.add(next);
            // update contexts
            String last1 = next.toLowerCase();
            String last2 = (context1 + " " + last1).trim();
            // keep context2 as last two words
            String[] parts = last2.split("\\s+");
            if (parts.length >= 2) {
                context2 = parts[parts.length - 2] + " " + parts[parts.length - 1];
            } else {
                context2 = "<s> " + last1;
            }
            context1 = last1;
            // stop at sentence end if we have enough
            if (out.size() >= 8 && (next.endsWith(".") || next.endsWith("!") || next.endsWith("?"))) break;
        }

        if (out.isEmpty()) return null;
        // clean up
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < out.size(); i++) {
            String w = out.get(i);
            if (w == null || w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(" ");
            sb.append(w);
        }
        String result = sb.toString().trim();
        if (result.isEmpty()) return null;
        // make it a bit presentable
        result = Character.toUpperCase(result.charAt(0)) + (result.length() > 1 ? result.substring(1) : "");
        if (!result.endsWith(".") && !result.endsWith("!") && !result.endsWith("?")) result += ".";
        // avoid parroting input exactly
        if (normalize(result).equals(normalize(input))) return null;
        // filter out low-signal stopword chains
        String[] words = result.split("\\s+");
        int contentWords = 0;
        for (String w : words) {
            String clean = normalize(w);
            if (!clean.isEmpty() && !isStopWord(clean)) contentWords++;
        }
        if (words.length < 4 || contentWords < 2) return null;
        if (isStopWord(normalize(words[0]))) return null;
        return result;
    }

    private String pickKnownTopicWord(List<String> inTokens) {
        // prefer a word from input that exists in vocab and is not too common
        for (int i = inTokens.size() - 1; i >= 0; i--) {
            String w = inTokens.get(i).toLowerCase().replaceAll("[^a-z0-9]", "");
            if (w.length() >= 4 && vocab.contains(w) && !isCommon(w)) return w;
        }
        return null;
    }

    private boolean isCommon(String w) {
        return w.equals("what") || w.equals("when") || w.equals("where") || w.equals("which") || w.equals("have")
                || w.equals("this") || w.equals("that") || w.equals("with") || w.equals("your") || w.equals("about")
                || w.equals("just") || w.equals("tell") || w.equals("please") || w.equals("know");
    }

    private String pickNext(String context2, String context1) {
        // try bigram context (2 words), then unigram, then <s>
        List<String> options = transitions.get(context2.toLowerCase());
        if (options == null || options.isEmpty()) options = transitions.get(context1.toLowerCase());
        if (options == null || options.isEmpty()) options = transitions.get("<s>");
        if (options == null || options.isEmpty()) return null;
        return options.get(RNG.nextInt(options.size()));
    }

    public synchronized void save() {
        try {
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
            int start = Math.max(0, examples.size() - 500); // cap stored examples
            for (int i = start; i < examples.size(); i++) {
                JSONArray pair = new JSONArray();
                pair.put(examples.get(i)[0]);
                pair.put(examples.get(i)[1]);
                ex.put(pair);
            }
            root.put("examples", ex);

            // store transitions compactly as object of key -> string (space-joined tokens, capped)
            JSONObject tr = new JSONObject();
            int count = 0;
            for (Map.Entry<String, List<String>> e : transitions.entrySet()) {
                List<String> v = e.getValue();
                if (v == null || v.isEmpty()) continue;
                // store as joined with \u0001 separator (safe)
                StringBuilder sb = new StringBuilder();
                int lim = Math.min(v.size(), 60);
                for (int i = 0; i < lim; i++) {
                    if (i > 0) sb.append('\u0001');
                    sb.append(v.get(i));
                }
                tr.put(e.getKey(), sb.toString());
                count++;
                if (count > 4000) break; // cap size
            }
            root.put("transitions", tr);

            JSONArray vc = new JSONArray();
            int vcount = 0;
            for (String v : vocab) { vc.put(v); vcount++; if (vcount > 4000) break; }
            root.put("vocab", vc);

            JSONArray co = new JSONArray();
            int cstart = Math.max(0, corpus.size() - 2000);
            for (int i = cstart; i < corpus.size(); i++) co.put(corpus.get(i));
            root.put("corpus", co);

            File f = stateFile();
            File tmp = new File(f.getParentFile(), "state.tmp");
            FileOutputStream fos = new FileOutputStream(tmp);
            fos.write(root.toString().getBytes("UTF-8"));
            fos.flush();
            fos.close();
            if (f.exists()) f.delete();
            tmp.renameTo(f);
        } catch (Exception e) {
            // ignore save errors; model still works in memory
        }
    }

    public synchronized final void load() {
        try {
            File f = stateFile();
            if (!f.exists()) return;
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            FileInputStream fis = new FileInputStream(f);
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) baos.write(buf, 0, n);
            fis.close();
            JSONObject root = new JSONObject(new String(baos.toByteArray(), "UTF-8"));
            modelName = root.optString("modelName", modelName);
            trainedSamples = root.optInt("trainedSamples", 0);
            lastTrained = root.optLong("lastTrained", 0);

            knowledge.clear();
            JSONArray kb = root.optJSONArray("knowledge");
            if (kb != null) for (int i = 0; i < kb.length(); i++) knowledge.add(kb.optString(i));

            restrictions.clear();
            JSONArray rs = root.optJSONArray("restrictions");
            if (rs != null) for (int i = 0; i < rs.length(); i++) restrictions.add(rs.optString(i));

            examples.clear();
            JSONArray ex = root.optJSONArray("examples");
            if (ex != null) for (int i = 0; i < ex.length(); i++) {
                JSONArray pair = ex.optJSONArray(i);
                if (pair != null && pair.length() >= 2) examples.add(new String[]{pair.optString(0), pair.optString(1)});
            }

            transitions.clear();
            JSONObject tr = root.optJSONObject("transitions");
            if (tr != null) {
                Iterator<String> keys = tr.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    String v = tr.optString(k, "");
                    if (v.isEmpty()) continue;
                    String[] parts = v.split("\u0001");
                    List<String> list = new ArrayList<String>(Arrays.asList(parts));
                    transitions.put(k, list);
                }
            }

            vocab.clear();
            JSONArray vc = root.optJSONArray("vocab");
            if (vc != null) for (int i = 0; i < vc.length(); i++) vocab.add(vc.optString(i));

            corpus.clear();
            JSONArray co = root.optJSONArray("corpus");
            if (co != null) for (int i = 0; i < co.length(); i++) corpus.add(co.optString(i));
        } catch (Exception e) {
            // start fresh if corrupt
        }
    }
}
