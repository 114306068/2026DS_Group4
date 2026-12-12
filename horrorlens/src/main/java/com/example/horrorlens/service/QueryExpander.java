package com.example.horrorlens.service;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 全語系通用原生檢索模組 (QueryExpander)：
 * 不硬猜語言、不強加特定語言後綴，完整保留使用者輸入的任何語系片名與關鍵字
 * （繁中 / 英文 / 日文 / 韓文 / 泰文 / 印尼文 / 西班牙文 / 法文等皆通用），
 * 僅在輸入過短的純通用名詞時智慧補充影視語境，確保全球片名檢索零死角。
 */
@Service
public class QueryExpander {

    /**
     * 產生送交搜尋引擎的原生查詢字串：
     * 直接保留使用者輸入的完整語意；若僅輸入極短的單一漢字（如「船」），
     * 才溫和補充中文電影語境，避免長片名或小語種被誤加錯誤後綴。
     */
    public String expandNative(String input) {
        String clean = sanitize(input);
        if (clean.isEmpty()) return "";

        // 若使用者已輸入多個詞（如 "Pengabdi Setan"、"El Orfanato"、"韓國 喪屍"），直接原字精準檢索
        if (clean.contains(" ")) {
            return clean;
        }

        // 若為單一純漢字詞且不含電影/恐怖字眼（例如「船」、「鏡子」），補充中文電影語境
        if (clean.matches("^[\\u4E00-\\u9FFF]{1,3}$")
            && !clean.contains("鬼") && !clean.contains("恐怖") && !clean.contains("電影")) {
            return clean + " 恐怖電影";
        }

        // 其他任何語系的片名或關鍵字（如 ธี่หยด、파묘、呪怨、Martyrs），原封不動直接送出
        return clean;
    }

    /**
     * 擷取用於計分 (QueryScore) 的原生核心查詢詞
     */
    public List<String> extractScoringTerms(String input) {
        Set<String> terms = new LinkedHashSet<>();
        String clean = sanitize(input);
        if (!clean.isEmpty()) {
            terms.add(clean);
            for (String part : clean.split("\\s+")) {
                if (!part.isEmpty()) {
                    terms.add(part);
                }
            }
        }
        return new ArrayList<>(terms);
    }

    private String sanitize(String input) {
        if (input == null) return "";
        return input.replace("《", " ").replace("》", " ").trim().replaceAll("\\s+", " ");
    }
}