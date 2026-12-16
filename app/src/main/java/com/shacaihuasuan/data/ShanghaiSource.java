package com.shacaihuasuan.data;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ShanghaiSource {
    public static final String BASE = "https://fgw.sh.gov.cn";
    public static final String LIST = BASE + "/fgw_jgjgdt/";

    /** 快速刷新：只取最新一天 XLS。 */
    public static XlsParser.Parsed fetchLatest(Context c) throws Exception {
        String article = findLatestArticle();
        if (article == null) throw new Exception("没有找到价格文章");
        String xurl = findXls(article);
        if (xurl == null) throw new Exception("没有找到 XLS");
        byte[] bytes = Network.getBytes(xurl);
        File f = new File(c.getFilesDir(), "sh_latest.xls");
        FileOutputStream fo = new FileOutputStream(f);
        fo.write(bytes); fo.close();
        return XlsParser.parse(f);
    }

    /** 完整刷新：并行拉最近 22 个工作日的 XLS，补足 30 天历史。 */
    public static List<XlsParser.Parsed> fetchRecent(Context c, int maxDays) throws Exception {
        String html = Network.get(LIST);
        Matcher m = Pattern.compile("href=\"(/fgw_jgjgdt/\\d{8}/[^\"]+\\.html)\"[^>]*title=\"([^\"]+)\"")
                .matcher(html);
        List<String> articles = new ArrayList<>();
        while (m.find() && articles.size() < maxDays) {
            if (m.group(2).contains("主要主副食品品种价格信息表")) articles.add(m.group(1));
        }
        if (articles.isEmpty()) throw new Exception("没有找到价格文章");

        ExecutorService ex = Executors.newFixedThreadPool(8);
        List<Future<XlsParser.Parsed>> fs = new ArrayList<>();
        for (String a : articles) {
            fs.add(ex.submit(() -> {
                String xurl = findXls(a);
                if (xurl == null) return null;
                byte[] bytes = Network.getBytes(xurl);
                File f = File.createTempFile("sh_", ".xls", c.getCacheDir());
                FileOutputStream fo = new FileOutputStream(f);
                fo.write(bytes);
                fo.close();
                XlsParser.Parsed p = XlsParser.parse(f);
                f.delete();
                return p;
            }));
        }
        List<XlsParser.Parsed> out = new ArrayList<>();
        for (Future<XlsParser.Parsed> f : fs) {
            try {
                XlsParser.Parsed p = f.get(25, TimeUnit.SECONDS);
                if (p != null) out.add(p);
            } catch (Exception ignored) {
            }
        }
        ex.shutdownNow();
        Collections.sort(out, (a, b) -> a.date.compareTo(b.date));
        return out;
    }

    private static String findLatestArticle() throws Exception {
        String html = Network.get(LIST);
        Matcher m = Pattern.compile("href=\"(/fgw_jgjgdt/\\d{8}/[^\"]+\\.html)\"[^>]*title=\"([^\"]+)\"")
                .matcher(html);
        String first = null;
        while (m.find()) {
            if (first == null) first = m.group(1);
            if (m.group(2).contains("主要主副食品品种价格信息表")) return m.group(1);
        }
        return first;
    }

    private static String findXls(String article) throws Exception {
        String ahtml = Network.get(BASE + article);
        Matcher x = Pattern.compile("href=\"([^\"]+\\.xls)\"").matcher(ahtml);
        if (!x.find()) return null;
        String xurl = x.group(1);
        if (xurl.startsWith("/")) xurl = BASE + xurl;
        return xurl;
    }
}
