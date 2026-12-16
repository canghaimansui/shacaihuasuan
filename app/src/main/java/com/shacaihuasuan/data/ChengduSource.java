package com.shacaihuasuan.data;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** 成都市城市居民生活价格服务公益平台（www.cdprice.cn）的品种价格。 */
public class ChengduSource {
    public static final String HOST = "https://www.cdprice.cn";
    public static final String LIST = HOST + "/price/newHomePageTowAction!getProductList.do";
    public static final String DETAIL = HOST + "/price/homePageAction!getProductDetail.do";

    /** 快速刷新：只取列表（1~2 秒），拿到今天的最新均价和日期。 */
    public static Model.CityData fetchFast(Context c) throws Exception {
        List<Row> rows = fetchList();
        return toCityData(rows, null);
    }

    /** 完整刷新：列表 + 每个品种的详情（近 7 天序列、今日最低/最高）。 */
    public static Model.CityData fetchFull(Context c) throws Exception {
        List<Row> rows = fetchList();
        Map<String, JSONObject> details = fetchDetails(rows);
        Model.CityData cd = toCityData(rows, details);
        saveCache(c, cd);
        return cd;
    }

    /** 兼容旧调用：完整刷新。 */
    public static Model.CityData fetch(Context c) throws Exception {
        return fetchFull(c);
    }

    private static class Row {
        String pid, name, date;
        int type;
        double price;
    }

    private static List<Row> fetchList() throws Exception {
        String res = post(LIST, "random=" + Math.random()
                + "&areaid=510100&marketid=&typeid=all&timeorder=&priceorder="
                + "&minprice=&maxprice=&productname=&page=1&pageSize=500&scType=");
        JSONObject root = new JSONObject(res);
        JSONObject data = root.optJSONObject("data");
        if (data == null) throw new Exception("成都数据为空");
        JSONArray pl = data.optJSONArray("productList");
        if (pl == null || pl.length() == 0) throw new Exception("成都品种为空");
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < pl.length(); i++) {
            JSONObject o = pl.getJSONObject(i);
            Row r = new Row();
            r.pid = o.optString("cltpro01id");
            r.name = o.optString("cltpro01001");
            r.date = o.optString("cltprc05001");
            r.type = o.optInt("cltpro01007", 1);
            r.price = o.optDouble("cltprc05007", 0);
            if (!r.pid.isEmpty() && !r.name.isEmpty()) rows.add(r);
        }
        if (rows.isEmpty()) throw new Exception("成都品种为空");
        return rows;
    }

    private static Map<String, JSONObject> fetchDetails(List<Row> rows) {
        Map<String, JSONObject> out = new HashMap<>();
        ExecutorService ex = Executors.newFixedThreadPool(10);
        List<Future<JSONObject>> fs = new ArrayList<>();
        for (Row r : rows) {
            final String pid = r.pid;
            fs.add(ex.submit(() -> {
                try {
                    String res = post(DETAIL, "random=" + Math.random()
                            + "&productid=" + URLEncoder.encode(pid, "UTF-8"));
                    return new JSONObject(res);
                } catch (Exception e) {
                    return null;
                }
            }));
        }
        for (int i = 0; i < rows.size(); i++) {
            try {
                JSONObject o = fs.get(i).get(15, TimeUnit.SECONDS);
                if (o != null) out.put(rows.get(i).pid, o);
            } catch (Exception ignored) {
            }
        }
        ex.shutdownNow();
        return out;
    }

    private static Model.CityData toCityData(List<Row> rows, Map<String, JSONObject> details) {
        Model.CityData cd = new Model.CityData();
        cd.meta.city = "成都";
        cd.meta.source = "成都市城市居民生活价格服务公益平台";
        cd.meta.sourceUrl = HOST;
        cd.meta.unit = "元/500g";
        String latest = "";
        for (Row r : rows) {
            Model.Product p = new Model.Product();
            p.city = "cd";
            p.id = "cd_" + r.pid;
            p.name = r.name;
            p.displayName = r.name;
            p.spec = "成都市";
            p.seriesType = "city";
            p.isMilk = false;
            p.unit = "元/500g";
            p.current = round(r.price);
            p.category = categoryByType(r.type, r.name);
            p.sub = sub(p.category, r.name);
            String date = r.date;
            if (details != null) {
                JSONObject det = details.get(r.pid);
                if (det != null) {
                    JSONObject d = det.optJSONObject("detail");
                    if (d != null) {
                        double avg = d.optDouble("avgprice", 0);
                        if (avg > 0) p.current = round(avg);
                        double mn = d.optDouble("minprice", 0);
                        double mx = d.optDouble("maxprice", 0);
                        if (mn > 0) p.todayMin = round(mn);
                        if (mx > 0) p.todayMax = round(mx);
                        String u = d.optString("cltpro01004", d.optString("cltpro01005", ""));
                        if (!u.isEmpty()) p.unit = u.replace("／", "/");
                        String cn = d.optString("cltpro01008", "");
                        p.category = categoryFromName(cn, p.name);
                        p.sub = sub(p.category, p.name);
                        String dd = d.optString("cltprc05001", "");
                        if (!dd.isEmpty() && dd.compareTo(date) > 0) date = dd;
                    }
                    JSONArray pl = det.optJSONArray("priceList");
                    if (pl != null) {
                        try {
                            for (int k = 0; k < pl.length(); k++) {
                                JSONObject x = pl.getJSONObject(k);
                                Model.Day day = new Model.Day();
                                day.date = x.optString("cltprc05001");
                                day.avg = round(x.optDouble("cltprc05007", 0));
                                if (!day.date.isEmpty()) p.series.add(day);
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
            if (p.series.isEmpty()) {
                Model.Day day = new Model.Day();
                day.date = date;
                day.avg = p.current;
                p.series.add(day);
            }
            Collections.sort(p.series, (a, b) -> a.date.compareTo(b.date));
            if (p.series.size() > 1) p.prev = p.series.get(p.series.size() - 2).avg;
            if (p.category == null || p.category.isEmpty()) p.category = categoryByType(r.type, r.name);
            if (date.compareTo(latest) > 0) latest = date;
            cd.products.add(p);
        }
        cd.meta.latestDate = latest;
        return cd;
    }

    static String categoryFromName(String cn, String name) {
        if (cn == null) return "";
        switch (cn) {
            case "蔬菜": return "veg";
            case "水果": return "fruit";
            case "水产": return "aqua";
            case "粮油": return "grain";
            case "奶": return "dairy";
            case "肉禽蛋": return name.contains("蛋") ? "dairy" : "meat";
            default: return "";
        }
    }

    static String sub(String cat, String name) {
        if ("meat".equals(cat)) {
            if (name.contains("猪") || name.contains("排骨")) return "pork";
            if (name.contains("牛")) return "beef";
            if (name.contains("羊")) return "lamb";
            return "chicken";
        }
        if ("dairy".equals(cat)) return name.contains("蛋") ? "egg" : "milk";
        if ("aqua".equals(cat)) return "fish";
        return "";
    }

    static double round(double v) { return Math.round(v * 100.0) / 100.0; }

    /** 缓存成旧格式数组，兼容读取；带 pid 与 catname。 */
    /** 把合并后的内存数据写盘，保证重启后不丢历史。 */
    public static void saveState(Context c, List<Model.Product> products) {
        Model.CityData cd = new Model.CityData();
        cd.products.addAll(products);
        saveCache(c, cd);
    }

    static void saveCache(Context c, Model.CityData cd) {
        try {
            JSONArray arr = new JSONArray();
            for (Model.Product p : cd.products) {
                JSONObject o = new JSONObject();
                String id = p.id != null && p.id.startsWith("cd_") ? p.id.substring(3) : p.id;
                o.put("pid", id);
                o.put("name", p.name);
                o.put("avg", p.current);
                if (p.todayMin != null) o.put("min", p.todayMin);
                if (p.todayMax != null) o.put("max", p.todayMax);
                o.put("unit", p.unit == null ? "" : p.unit);
                o.put("catname", categoryName(p.category));
                o.put("category", p.category);
                String date = p.series.isEmpty() ? "" : p.series.get(p.series.size() - 1).date;
                o.put("date", date);
                JSONArray ser = new JSONArray();
                for (Model.Day d : p.series) {
                    JSONObject x = new JSONObject();
                    x.put("date", d.date);
                    x.put("avg", d.avg);
                    ser.put(x);
                }
                o.put("series", ser);
                arr.put(o);
            }
            FileOutputStream fo = new FileOutputStream(new File(c.getFilesDir(), "cd_latest.json"));
            fo.write(arr.toString().getBytes("UTF-8"));
            fo.close();
        } catch (Exception ignored) {
        }
    }

    static String categoryName(String cat) {
        if ("veg".equals(cat)) return "蔬菜";
        if ("fruit".equals(cat)) return "水果";
        if ("meat".equals(cat)) return "肉禽蛋";
        if ("dairy".equals(cat)) return "奶";
        if ("aqua".equals(cat)) return "水产";
        if ("grain".equals(cat)) return "粮油";
        return "";
    }

    public static Model.CityData parseCache(String json) throws Exception {
        JSONArray products = new JSONArray(json);
        Model.CityData cd = new Model.CityData();
        cd.meta.city = "成都";
        cd.meta.source = "成都市城市居民生活价格服务公益平台";
        cd.meta.sourceUrl = HOST;
        cd.meta.unit = "元/500g";
        String latest = "";
        for (int i = 0; i < products.length(); i++) {
            JSONObject o = products.getJSONObject(i);
            Model.Product p = new Model.Product();
            p.city = "cd";
            p.id = "cd_" + o.optString("pid");
            p.name = o.optString("name");
            p.displayName = p.name;
            p.spec = "成都市";
            String cat = o.optString("category", "");
            if (cat.isEmpty()) cat = categoryFromName(o.optString("catname", ""), p.name);
            if (cat.isEmpty()) cat = category(o.optInt("typeid", 1));
            p.category = cat;
            p.sub = sub(cat, p.name);
            p.unit = o.optString("unit", "元/500g").replace("／", "/");
            p.current = round(o.optDouble("avg", o.optDouble("latest", 0)));
            p.tag = "参考";
            p.isMilk = false;
            double tmn = o.optDouble("min", 0), tmx = o.optDouble("max", 0);
            if (tmn > 0) p.todayMin = round(tmn);
            if (tmx > 0) p.todayMax = round(tmx);
            JSONArray ser = o.optJSONArray("series");
            if (ser != null) for (int k = 0; k < ser.length(); k++) {
                JSONObject x = ser.getJSONObject(k);
                Model.Day d = new Model.Day();
                d.date = x.optString("date");
                d.avg = round(x.optDouble("avg", 0));
                p.series.add(d);
            }
            String date = o.optString("date", "");
            if (p.series.isEmpty() && !date.isEmpty()) {
                Model.Day d = new Model.Day();
                d.date = date;
                d.avg = p.current;
                p.series.add(d);
            }
            Collections.sort(p.series, (a, b) -> a.date.compareTo(b.date));
            if (p.series.size() > 1) p.prev = p.series.get(p.series.size() - 2).avg;
            for (Model.Day d : p.series) if (d.date.compareTo(latest) > 0) latest = d.date;
            cd.products.add(p);
        }
        cd.meta.latestDate = latest;
        return cd;
    }

    static String categoryByType(int type, String name) {
        if (type == 4) return "fruit";
        if (type == 5) return "aqua";
        if (type == 2) return "grain";
        if (type == 1) return "veg";
        if (type == 3) return name.contains("蛋") || name.contains("奶") ? "dairy" : "meat";
        return "veg";
    }

    static String category(int typeId) {
        switch (typeId) {
            case 4: return "fruit";
            case 7: case 8: case 9: return "meat";
            case 10: case 11: return "dairy";
            case 5: return "aqua";
            case 2: return "grain";
            default: return "veg";
        }
    }

    static String post(String url, String body) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8");
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36");
        c.setRequestProperty("Referer", HOST + "/");
        c.getOutputStream().write(body.getBytes("UTF-8"));
        java.io.InputStream in = c.getInputStream();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) out.write(b, 0, n);
        in.close();
        c.disconnect();
        return out.toString("UTF-8");
    }
}
