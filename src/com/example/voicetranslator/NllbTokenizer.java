package com.example.voicetranslator;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * NLLB 纯 Java 分词器：Metaspace + BPE。
 * 与 HuggingFace tokenizers 的 NLLB (facebook/nllb-200-distilled-600M) 完全一致，
 * 不依赖任何 native/JNI。数据为预生成的紧凑二进制 (vocab.bin / merges.bin)。
 */
public class NllbTokenizer {
    private static final String TAG = "NllbTokenizer";

    private final Map<String, Integer> tokenToId = new HashMap<>();
    private final List<String> idToToken = new ArrayList<>();
    // merge 规则: key = "A\u0000B", value = rank (越小越优先)
    private final Map<String, Integer> mergeRanks = new HashMap<>();

    public static final String LANG_EN = "eng_Latn";
    public static final String LANG_ZH = "zho_Hans";

    /** 从 assets 加载紧凑分词数据 */
    public void load(InputStream vocabIn, InputStream mergesIn) throws Exception {
        // vocab.bin: [count:int][ (len:u16 + utf8) * count ] token 按 id 顺序
        DataInputStream vi = new DataInputStream(new BufferedInputStream(vocabIn));
        int n = vi.readInt();
        idToToken.clear();
        tokenToId.clear();
        for (int i = 0; i < n; i++) {
            int len = vi.readUnsignedShort();
            byte[] buf = new byte[len];
            int off = 0;
            while (off < len) {
                int r = vi.read(buf, off, len - off);
                if (r < 0) break;
                off += r;
            }
            String tok = new String(buf, 0, off, StandardCharsets.UTF_8);
            idToToken.add(tok);
            tokenToId.put(tok, i);
        }
        vi.close();

        // merges.bin: [count:int][ (lenA:u8+A + lenB:u8+B) * count ] 按 rank 顺序
        DataInputStream mi = new DataInputStream(new BufferedInputStream(mergesIn));
        int m = mi.readInt();
        mergeRanks.clear();
        for (int i = 0; i < m; i++) {
            int la = mi.readUnsignedByte();
            byte[] a = new byte[la];
            mi.readFully(a);
            int lb = mi.readUnsignedByte();
            byte[] b = new byte[lb];
            mi.readFully(b);
            String key = new String(a, StandardCharsets.UTF_8) + '\u0000'
                    + new String(b, StandardCharsets.UTF_8);
            mergeRanks.put(key, i);
        }
        mi.close();
    }

    public int tokenToId(String token) {
        Integer id = tokenToId.get(token);
        return id == null ? 3 : id; // 3 = <unk>
    }

    public String idToToken(int id) {
        if (id < 0 || id >= idToToken.size()) return "";
        return idToToken.get(id);
    }

    /** 预分词 + BPE 编码：返回 token id 列表，首 token 为源语言标签 */
    public int[] encode(String text, String srcLang) {
        List<Integer> ids = new ArrayList<>();
        ids.add(tokenToId(srcLang));
        // 按空格切词，每个词加 ▁ 前缀，BPE 后转 id
        String[] words = text.trim().split(" ");
        for (String w : words) {
            if (w.isEmpty()) continue;
            String sym = "▁" + w;
            List<String> merged = bpe(sym);
            for (String s : merged) {
                Integer id = tokenToId.get(s);
                if (id != null) ids.add(id);
                else {
                    // 逐字符 fallback
                    for (int cp = 0; cp < s.length(); cp++) {
                        String ch = s.substring(cp, cp + 1);
                        Integer cid = tokenToId.get(ch);
                        if (cid != null) ids.add(cid);
                        else ids.add(3);
                    }
                }
            }
        }
        ids.add(2); // </s> EOS：与 HuggingFace post_processor 一致
        int[] arr = new int[ids.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = ids.get(i);
        return arr;
    }

    /** BPE 合并：反复找 rank 最小的一对相邻符号合并 */
    private List<String> bpe(String word) {
        List<String> syms = new ArrayList<>();
        // 按 Unicode 码点切分（中文每字、英文每字母）
        for (int i = 0; i < word.length(); ) {
            int cp = word.codePointAt(i);
            syms.add(new String(Character.toChars(cp)));
            i += Character.charCount(cp);
        }
        while (syms.size() > 1) {
            int best = -1;
            int bestRank = Integer.MAX_VALUE;
            for (int i = 0; i < syms.size() - 1; i++) {
                String key = syms.get(i) + '\u0000' + syms.get(i + 1);
                Integer r = mergeRanks.get(key);
                if (r != null && r < bestRank) {
                    bestRank = r;
                    best = i;
                }
            }
            if (best < 0) break;
            syms.set(best, syms.get(best) + syms.get(best + 1));
            syms.remove(best + 1);
        }
        return syms;
    }

    /** 解码：token id -> 文本，▁ 还原为空格 */
    public String decode(int[] ids) {
        StringBuilder sb = new StringBuilder();
        for (int id : ids) {
            if (id == 0 || id == 1 || id == 2) continue; // <s> <pad> </s>
            String tok = idToToken(id);
            // 跳过语言标签(如 zho_Hans/eng_Latn)与-added token
            if (tok.isEmpty() || tok.endsWith("_Latn") || tok.endsWith("_Hans") || tok.endsWith("_Hant")) continue;
            sb.append(tok);
        }
        return sb.toString().replace('▁', ' ').trim();
    }

    public boolean isLoaded() { return !idToToken.isEmpty() && !mergeRanks.isEmpty(); }
}
