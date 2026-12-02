package com.example.horrorlens.service;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 查詢擴充模組 (QueryExpander)：
 * 使用 HashMap 維護中英文恐怖電影片名、類型、人物對照表，
 * 自動產生中文與英文兩組搜尋字串。
 */
@Service
public class QueryExpander {

    private final Map<String, String> synonyms = new LinkedHashMap<>();

    public QueryExpander() {
        initSynonyms();
    }

    private void initSynonyms() {
        // 經典片名中英對照 (報告 p.2)
        synonyms.put("咒", "Incantation");
        synonyms.put("逃出絕命鎮", "Get Out");
        synonyms.put("噤界", "A Quiet Place");
        synonyms.put("陰兒房", "Insidious");
        synonyms.put("仲夏魘", "Midsommar");
        synonyms.put("薩滿", "The Medium");
        synonyms.put("厲陰宅", "The Conjuring");
        synonyms.put("鬼影實錄", "Paranormal Activity");
        synonyms.put("鬼店", "The Shining");
        synonyms.put("感染", "Infection");
        synonyms.put("咒怨", "Ju-on The Grudge");
        synonyms.put("七夜怪談", "Ringu The Ring");
        synonyms.put("粽邪", "The Rope Curse");
        synonyms.put("返校", "Detention");
        synonyms.put("牠", "It");
        synonyms.put("屍速列車", "Train to Busan");
        synonyms.put("破墓", "Exhuma");
        synonyms.put("長腿", "Longlegs");
        synonyms.put("宿怨", "Hereditary");
        synonyms.put("鬼手鬼手請開口", "Talk to Me");
        synonyms.put("異形", "Alien Romulus");
        synonyms.put("沉默的羔羊", "The Silence of the Lambs");
        synonyms.put("奪魂鋸", "Saw");
        synonyms.put("孤兒怨", "Orphan");
        synonyms.put("哭聲", "The Wailing");
        synonyms.put("見鬼", "The Eye");
        synonyms.put("雙瞳", "Double Vision");

        // 類型與地區中英對照 (報告 p.2 & p.5)
        synonyms.put("喪屍", "zombie");
        synonyms.put("殭屍", "zombie hopping vampire");
        synonyms.put("心理恐怖", "psychological horror");
        synonyms.put("靈異", "supernatural ghost");
        synonyms.put("宗教", "religious");
        synonyms.put("民俗", "folklore");
        synonyms.put("殺人魔", "slasher");
        synonyms.put("惡魔", "demon");
        synonyms.put("巫術", "witchcraft");
        synonyms.put("吸血鬼", "vampire");
        synonyms.put("邪教", "cult");
        synonyms.put("血腥", "gore");
        synonyms.put("詛咒", "curse");
        synonyms.put("驅魔", "exorcism");
        synonyms.put("都市怪談", "urban legend");
        synonyms.put("韓國", "Korea Korean");
        synonyms.put("日本", "Japan Japanese");
        synonyms.put("台灣", "Taiwan Taiwanese");
        synonyms.put("泰國", "Thailand Thai");
        synonyms.put("香港", "Hong Kong");
        synonyms.put("歐美", "Hollywood Western");

        // 導演與人物中英對照 (報告 p.3)
        synonyms.put("柯孟融", "Kevin Ko");
        synonyms.put("溫子仁", "James Wan");
        synonyms.put("徐漢強", "John Hsu");
        synonyms.put("王淨", "Gingle Wang");
        synonyms.put("伊藤潤二", "Junji Ito");
        synonyms.put("史蒂芬金", "Stephen King");
    }

    /**
     * 產生中文搜尋字串：保留原查詢詞並補上「恐怖電影」語境後綴
     */
    public String expandZh(String input) {
        String clean = sanitize(input);
        if (clean.contains("恐怖") || clean.contains("鬼片") || clean.contains("驚悚")) {
            return clean + " 電影";
        }
        return clean + " 恐怖電影";
    }

    /**
     * 產生英文搜尋字串：比對 synonyms 對照表轉換對應英文片名或類型，並加上 "horror movie"
     */
    public String expandEn(String input) {
        String clean = sanitize(input);
        List<String> matchedEnTokens = new ArrayList<>();

        for (Map.Entry<String, String> entry : synonyms.entrySet()) {
            if (clean.contains(entry.getKey())) {
                matchedEnTokens.add(entry.getValue());
            }
        }

        // 保留使用者原本輸入的英文單字（例如 "Stephen King" 或 "A24"）
        for (String token : clean.split("\\s+")) {
            if (token.matches(".*[a-zA-Z0-9]+.*")) {
                matchedEnTokens.add(token);
            }
        }

        if (matchedEnTokens.isEmpty()) {
            return clean + " horror movie";
        }
        return String.join(" ", matchedEnTokens) + " horror movie";
    }

    /**
     * 擷取所有用於計分 (QueryScore) 的中英文核心查詢詞
     */
    public List<String> extractScoringTerms(String input) {
        Set<String> terms = new LinkedHashSet<>();
        String clean = sanitize(input);
        for (String part : clean.split("\\s+")) {
            if (!part.isEmpty()) {
                terms.add(part);
            }
        }
        for (Map.Entry<String, String> entry : synonyms.entrySet()) {
            if (clean.contains(entry.getKey())) {
                terms.add(entry.getKey());
                for (String enPart : entry.getValue().split("\\s+")) {
                    if (enPart.length() >= 3) {
                        terms.add(enPart);
                    }
                }
            }
        }
        return new ArrayList<>(terms);
    }

    private String sanitize(String input) {
        if (input == null) return "";
        // 去除書名號《》避免干擾比對
        return input.replace("《", " ").replace("》", " ").trim().replaceAll("\\s+", " ");
    }
}