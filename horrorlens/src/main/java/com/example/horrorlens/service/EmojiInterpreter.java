package com.example.horrorlens.service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Emoji 判斷模組：把使用者輸入的 emoji 翻成可以搜尋的文字。
 *
 * <p>沒有這一步時，{@link QueryExpander} 清理輸入會把 emoji 當成雜訊刪掉，只輸入 👻 就會變成空查詢。
 *
 * <p><b>判斷順序：</b>
 * <ol>
 *   <li>片名組合：幾個 emoji 一起出現代表特定電影，例如 🤡🎈 → 牠；</li>
 *   <li>單一主題：👻 → 鬼、🧟 → 喪屍；國旗 🇯🇵 → 日本；</li>
 *   <li>都沒有對應，而且查詢裡沒有其他線索時，用 emoji 的 Unicode 英文名稱搜尋，例如 🍕 → slice of pizza。
 *       如果已經有文字或其他認得的 emoji，就把它當裝飾忽略（例如「咒 😂」→ 咒）。</li>
 * </ol>
 * 查詢裡的文字是英文等非中文時用英文詞，否則用中文詞。
 *
 * <p>只有靜態方法、沒有狀態，所以不需要交給 Spring 管理。
 */
public final class EmojiInterpreter {

    /** 一個意思的中英文寫法 */
    private record Meaning(String zh, String en) {
        String in(boolean english) {
            return english ? en : zh;
        }
    }

    /** 片名組合：parts 裡的 emoji 全部出現（順序不限）才算命中 */
    private record Combo(String parts, Meaning title) {}

    /** 片名組合表，由上往下比對，先命中的先用掉那幾個 emoji */
    private static final List<Combo> MOVIE_COMBOS = List.of(
        new Combo("🤡🎈", new Meaning("牠 小丑回魂", "It clown")),
        new Combo("🧟🚆", new Meaning("屍速列車", "Train to Busan")),
        new Combo("🧟🚄", new Meaning("屍速列車", "Train to Busan")),
        new Combo("👻📺", new Meaning("七夜怪談", "The Ring")),
        new Combo("👧📺", new Meaning("七夜怪談", "The Ring")),
        new Combo("🔪🚿", new Meaning("驚魂記", "Psycho")),
        new Combo("🪓🏨", new Meaning("鬼店", "The Shining")),
        new Combo("🐑🤫", new Meaning("沉默的羔羊", "The Silence of the Lambs")),
        new Combo("🤫👽", new Meaning("噤界", "A Quiet Place")),
        new Combo("🌸👑", new Meaning("仲夏魘", "Midsommar"))
    );

    /** 單一 emoji 的主題對照表 */
    private static final Map<String, Meaning> THEMES = Map.ofEntries(
        Map.entry("👻", new Meaning("鬼", "ghost")),
        Map.entry("🧟", new Meaning("喪屍", "zombie")),
        Map.entry("🧛", new Meaning("吸血鬼", "vampire")),
        Map.entry("🦇", new Meaning("吸血鬼", "vampire")),
        Map.entry("🐺", new Meaning("狼人", "werewolf")),
        Map.entry("🤡", new Meaning("小丑", "clown")),
        Map.entry("😈", new Meaning("惡魔", "demon")),
        Map.entry("👿", new Meaning("惡魔", "demon")),
        Map.entry("👹", new Meaning("妖怪", "monster")),
        Map.entry("👺", new Meaning("妖怪", "monster")),
        Map.entry("👽", new Meaning("外星人", "alien")),
        Map.entry("👾", new Meaning("外星人", "alien")),
        Map.entry("🤖", new Meaning("機器人", "robot")),
        Map.entry("🧙", new Meaning("女巫", "witch")),
        Map.entry("🔮", new Meaning("巫術", "witchcraft")),
        Map.entry("💀", new Meaning("死亡", "death")),
        Map.entry("☠", new Meaning("死亡", "death")),
        Map.entry("⚰", new Meaning("棺材", "coffin")),
        Map.entry("🪦", new Meaning("墓園", "graveyard")),
        Map.entry("🔪", new Meaning("殺人魔", "slasher")),
        Map.entry("🪓", new Meaning("殺人魔", "slasher")),
        Map.entry("🪚", new Meaning("奪魂鋸", "Saw")),
        Map.entry("🩸", new Meaning("血腥", "gore")),
        Map.entry("🦈", new Meaning("鯊魚", "shark")),
        Map.entry("🐊", new Meaning("鱷魚", "crocodile")),
        Map.entry("🐍", new Meaning("蛇", "snake")),
        Map.entry("🕷", new Meaning("蜘蛛", "spider")),
        Map.entry("🐙", new Meaning("海怪", "sea monster")),
        Map.entry("🪆", new Meaning("娃娃", "doll")),
        Map.entry("🎎", new Meaning("娃娃", "doll")),
        Map.entry("🧸", new Meaning("玩偶", "toy")),
        Map.entry("🏠", new Meaning("鬼屋", "haunted house")),
        Map.entry("🏚", new Meaning("鬼屋", "haunted house")),
        Map.entry("🏥", new Meaning("醫院", "hospital")),
        Map.entry("🏫", new Meaning("學校", "school")),
        Map.entry("🏨", new Meaning("旅館", "hotel")),
        Map.entry("⛪", new Meaning("驅魔", "exorcism")),
        Map.entry("✝", new Meaning("驅魔", "exorcism")),
        Map.entry("🚆", new Meaning("列車", "train")),
        Map.entry("🌲", new Meaning("森林", "forest")),
        Map.entry("🌊", new Meaning("海", "sea")),
        Map.entry("🌽", new Meaning("玉米田", "cornfield")),
        Map.entry("🎃", new Meaning("萬聖節", "Halloween")),
        Map.entry("🎄", new Meaning("聖誕節", "Christmas")),
        Map.entry("🎅", new Meaning("聖誕節", "Christmas")),
        Map.entry("😱", new Meaning("最恐怖", "scariest")),
        Map.entry("😨", new Meaning("最恐怖", "scariest")),
        Map.entry("🎬", new Meaning("恐怖片推薦", "best horror movies")),
        Map.entry("🍿", new Meaning("恐怖片推薦", "best horror movies")),
        Map.entry("▶", new Meaning("線上看", "watch online"))
    );

    private static final int ZERO_WIDTH_JOINER = 0x200D;
    private static final int REGIONAL_A = 0x1F1E6;
    private static final int REGIONAL_Z = 0x1F1FF;

    private EmojiInterpreter() {
    }

    /**
     * 把輸入裡的 emoji 換成文字。
     *
     * @param input 使用者輸入
     * @return 文字在前、emoji 的意思在後的查詢；沒有 emoji 時回傳原本的文字
     */
    public static String interpret(String input) {
        if (input == null || input.isEmpty()) return input;

        StringBuilder text = new StringBuilder();
        Set<String> emojis = new LinkedHashSet<>();
        Set<String> countries = new LinkedHashSet<>();
        boolean previousWasEmoji = false;

        // ---- 1. 把輸入拆成「文字」和「emoji」 ----
        int[] cps = input.codePoints().toArray();
        for (int i = 0; i < cps.length; i++) {
            int cp = cps[i];
            // 膚色、性別、顯示樣式等修飾符號，以及連接 emoji 的 ZWJ：沒有自己的意思，直接略過。
            // ZWJ 只在 emoji 後面才略過，因為印地文、波斯文的正常拼寫也會用到它
            if (isModifier(cp) || (cp == ZERO_WIDTH_JOINER && previousWasEmoji)) continue;

            if (isRegional(cp) && i + 1 < cps.length && isRegional(cps[i + 1])) {
                // 國旗由兩個「區域字母」組成，例如 🇯🇵 = J + P
                countries.add("" + (char) ('A' + cp - REGIONAL_A) + (char) ('A' + cps[i + 1] - REGIONAL_A));
                i++;
                text.append(' ');
                previousWasEmoji = true;
            } else if (cp > 0xFF && Character.isEmoji(cp)) {
                // cp > 0xFF：Unicode 把數字 0-9、#、*、© 也算成 emoji，這裡要排除
                emojis.add(Character.toString(cp));
                text.append(' ');
                previousWasEmoji = true;
            } else {
                text.appendCodePoint(cp);
                previousWasEmoji = false;
            }
        }
        if (emojis.isEmpty() && countries.isEmpty()) return text.toString();

        // ---- 2. 依序翻譯：國旗 → 片名組合 → 單一主題 ----
        String plainText = text.toString().trim().replaceAll("\\s+", " ");
        boolean english = prefersEnglish(plainText);
        Set<String> words = new LinkedHashSet<>();

        for (String code : countries) {
            words.add(Locale.of("", code).getDisplayCountry(english ? Locale.ENGLISH : Locale.TRADITIONAL_CHINESE));
        }
        for (Combo combo : MOVIE_COMBOS) {
            List<String> parts = combo.parts().codePoints().mapToObj(Character::toString).toList();
            if (emojis.containsAll(parts)) {
                words.add(combo.title().in(english));
                parts.forEach(emojis::remove);
            }
        }
        for (String emoji : emojis) {
            Meaning meaning = THEMES.get(emoji);
            if (meaning != null) words.add(meaning.in(english));
        }

        // ---- 3. 完全沒有線索時，退回 Unicode 英文名稱 ----
        if (words.isEmpty() && plainText.isEmpty()) {
            for (String emoji : emojis) {
                String name = Character.getName(emoji.codePointAt(0));
                if (name != null) words.add(name.toLowerCase(Locale.ROOT));
            }
        }
        return (plainText + " " + String.join(" ", words)).trim();
    }

    /** 膚色（1F3FB–1F3FF）、性別符號、文字／圖形樣式選擇符、鍵帽外框 */
    private static boolean isModifier(int cp) {
        return (cp >= 0x1F3FB && cp <= 0x1F3FF)
            || cp == 0x2640 || cp == 0x2642
            || cp == 0xFE0E || cp == 0xFE0F || cp == 0x20E3;
    }

    private static boolean isRegional(int cp) {
        return cp >= REGIONAL_A && cp <= REGIONAL_Z;
    }

    /** 有文字，而且不是中文（沒有漢字，或含有假名）時用英文詞 */
    private static boolean prefersEnglish(String text) {
        boolean hasLetter = text.codePoints().anyMatch(Character::isLetter);
        boolean hasHan = text.codePoints().anyMatch(Character::isIdeographic);
        boolean hasKana = text.matches(".*[\\u3040-\\u30FF].*");
        return hasLetter && (!hasHan || hasKana);
    }
}
