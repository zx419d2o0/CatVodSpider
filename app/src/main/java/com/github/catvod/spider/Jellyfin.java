package com.github.catvod.spider;

import android.content.Context;
import android.text.TextUtils;

import com.github.catvod.bean.Class;
import com.github.catvod.bean.Result;
import com.github.catvod.bean.Vod;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Json;
import com.github.catvod.utils.Notify;
import com.google.gson.JsonObject;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * @author Qile
 */
public class Jellyfin extends Spider {
    private String embyHost;
    private String embyToken;
    private String userId;
    private Map<String, String> getHeader() {
        Map<String, String> headers = new HashMap<>();
        headers.put("X-Emby-Token", embyToken);
        return headers;
    }

    @Override
    public void init(Context context, String extend) {
        JsonObject ext = Json.safeObject(extend);
        embyHost = ext.get("server").getAsString();
        embyToken = ext.get("token").getAsString();
        String content = request("/Users");
        try {
            JSONArray Users = new JSONArray(content);
            if (Users.length() > 0) {
                userId = Users.optJSONObject(0).optString("Id");
            }
        } catch (JSONException e) {
            Notify.show("初始化失败: " + e.toString());
        }
    }

    private String request(String path) {
        String base = embyHost.endsWith("/") ? embyHost.substring(0, embyHost.length() - 1) : embyHost;
        String normalizedPath = path.startsWith("/") ? path : "/" + path;
        String url = base + normalizedPath;
        return OkHttp.string(url, getHeader());
    }

    @Override
    public String homeContent(boolean filter) {
        List<Class> classes = new ArrayList<>();
        JSONObject filterConfig = new JSONObject();
        String content = request("/Library/VirtualFolders/Query");
        if (content == null || content.trim().isEmpty()) {
            return Result.string(classes, filterConfig);
        }
        try {
            JSONObject root = new JSONObject(content);
            JSONArray items = root.optJSONArray("Items");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject obj = items.optJSONObject(i);
                    if (obj == null) continue;

                    String name = obj.optString("Name").trim();
                    String itemId = obj.optString("ItemId").trim();
                    if (itemId.isEmpty()) {
                        itemId = obj.optString("Id").trim();
                    }
                    if (name.isEmpty() || itemId.isEmpty()) continue;

                    classes.add(new Class(itemId, name));
                    if (filter) {
                        JSONArray values = new JSONArray();
                        values.put(new JSONObject().put("n", "名称正序").put("v", "SortName:Ascending"));
                        values.put(new JSONObject().put("n", "名称倒序").put("v", "SortName:Descending"));

                        JSONArray filters = new JSONArray();
                        filters.put(new JSONObject()
                                .put("key", "sort")
                                .put("name", "名称")
                                .put("value", values));

                        filterConfig.put(itemId, filters);
                    }
                }
            }
            return Result.string(classes, filterConfig);
        } catch (JSONException e) {
            return Result.error(e.toString());
        }
    }

    @Override
    public String homeVideoContent() {
        List<Vod> list = new ArrayList<>();
        String path = "/Users/" + userId
                + "/Items?Recursive=true&Filters=IsResumable&SortBy=DatePlayed&SortOrder=Descending&Limit=20";
        String content = request(path);
        if (content == null || content.trim().isEmpty()) {
            return Result.string(list);
        }
        try {
            JSONObject root = new JSONObject(content);
            JSONArray items = root.optJSONArray("Items");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject obj = items.optJSONObject(i);
                    if (obj == null) continue;

                    String id = obj.optString("Id").trim();
                    String name = obj.optString("Name").trim();
                    if (id.isEmpty() || name.isEmpty()) continue;

                    String type = obj.optString("Type", "").trim();
                    String vodId = buildVodId(id, type);

                    String pic = buildVodPic(id, obj);
                    if (pic.isEmpty()) {
                        JSONArray backdrops = obj.optJSONArray("BackdropImageTags");
                        if (backdrops != null && backdrops.length() > 0) {
                            String backdropTag = backdrops.optString(0, "").trim();
                            if (!backdropTag.isEmpty() && embyHost != null && !embyHost.isEmpty()) {
                                pic = embyHost + "/Items/" + id + "/Images/Backdrop/0?maxWidth=600&tag=" + backdropTag;
                            }
                        }
                    }

                    String remarks = "";
                    JSONObject userData = obj.optJSONObject("UserData");
                    if (userData != null) {
                        long posTicks = userData.optLong("PlaybackPositionTicks", 0L);
                        double playedPct = userData.optDouble("PlayedPercentage", 0D);
                        String posText = formatTicks(posTicks);
                        if (!posText.isEmpty() && playedPct > 0) {
                            remarks = "续播 " + posText + " · " + Math.round(playedPct) + "%";
                        } else if (!posText.isEmpty()) {
                            remarks = "续播 " + posText;
                        } else if (playedPct > 0) {
                            remarks = "已看 " + Math.round(playedPct) + "%";
                        }
                    }

                    Vod vod = new Vod();
                    vod.setVodId(vodId);
                    vod.setVodName(name);
                    vod.setVodPic(pic);
                    vod.setVodRemarks(remarks);
                    list.add(vod);
                }
            }
            return Result.string(list);
        } catch (JSONException e) {
            return Result.error(e.toString());
        }
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) {
        String parentId = parseCategoryTid(tid);

        String sort = (extend == null || extend.get("sort") == null || extend.get("sort").isEmpty())
                ? "DateCreated:Descending"
                : extend.get("sort");

        String sortBy = "DateCreated";
        String sortOrder = "Descending";
        if (sort.contains(":")) {
            String[] parts = sort.split(":", 2);
            sortBy = parts[0];
            sortOrder = parts[1];
        } else {
            sortBy = sort;
            sortOrder = "Ascending";
        }

        int page = (pg == null || pg.isEmpty()) ? 1 : Math.max(1, Integer.parseInt(pg));
        int limit = 20;
        int startIndex = (page - 1) * limit;

        String url = "/Items?ParentId=" + parentId
                + "&Recursive=true"
                + "&IncludeItemTypes=Movie,Series,MusicVideo,BoxSet"
                + "&StartIndex=" + startIndex
                + "&Limit=" + limit
                + "&SortBy=" + sortBy
                + "&SortOrder=" + sortOrder;

        List<Vod> list = new ArrayList<>();
        String content = request(url);
        if (content == null || content.trim().isEmpty()) {
            return Result.get().vod(list).page(page, page, 0, limit).string();
        }

        try {
            JSONObject root = new JSONObject(content);
            int total = root.optInt("TotalRecordCount", 0);
            JSONArray items = root.optJSONArray("Items");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject obj = items.optJSONObject(i);
                    if (obj == null) continue;

                    String id = obj.optString("Id", "").trim();
                    String name = obj.optString("Name", "").trim();
                    if (id.isEmpty() || name.isEmpty()) continue;

                    String type = obj.optString("Type", "").trim();
                    String vodId = buildVodId(id, type);
                    String pic = buildVodPic(id, obj);

                    if ("BoxSet".equalsIgnoreCase(type)) {
                        boolean isFolder = obj.optBoolean("IsFolder", true);
                        list.add(new Vod(vodId, name, pic, type, isFolder));
                    } else {
                        Vod vod = new Vod();
                        vod.setVodId(vodId);
                        vod.setVodName(name);
                        vod.setVodPic(pic);
                        vod.setVodRemarks(type);
                        list.add(vod);
                    }
                }
            }
            int pageCount = total > 0 ? (int) Math.ceil((double) total / limit) : page;
            return Result.get().vod(list).page(page, Math.max(page, pageCount), list.size(), total).string();
        } catch (JSONException e) {
            return Result.error(e.toString());
        }
    }

    @Override
    public String detailContent(List<String> ids) throws JSONException {
        if (ids == null || ids.isEmpty()) {
            return Result.error("缺少条目 ID");
        }
        String raw = ids.get(0).trim();
        if (raw.isEmpty()) {
            return Result.error("条目 ID 为空");
        }

        String id = raw;
        String type = "";
        if (raw.startsWith("{")) {
            JSONObject meta = new JSONObject(raw);
            id = meta.optString("id", "").trim();
            type = meta.optString("type", "").trim();
        }
        if (id.isEmpty()) {
            return Result.error("条目 ID 无效");
        }

        if (type.isEmpty()) {
            String itemJson = request("/Users/" + userId + "/Items/" + id + "?Fields=Type");
            if (itemJson != null && !itemJson.trim().isEmpty()) {
                type = new JSONObject(itemJson).optString("Type", "").trim();
            }
        }

        Vod vod;
        if ("Series".equalsIgnoreCase(type)) {
            vod = parseSeriesDetail(embyHost, id, raw);
        } else if ("MusicVideo".equalsIgnoreCase(type)) {
            vod = parseMusicVideoDetail(embyHost, id, raw);
        } else {
            vod = parseMovieDetail(embyHost, id, raw);
        }
        vod.setVodRemarks(type);
        return Result.string(vod);
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) {
        return Result.get().url(id.replace("***", "#")).header(getHeader()).string();
    }

    @Override
    public String searchContent(String key, boolean quick) {
        return searchContent(key, quick, "1");
    }

    @Override
    public String searchContent(String key, boolean quick, String pg) {
        List<Vod> list = new ArrayList<>();
        String term = key == null ? "" : key.trim();
        if (term.isEmpty()) {
            return Result.get().vod(list).string();
        }

        String encodedTerm = term;
        try {
            encodedTerm = URLEncoder.encode(term, "UTF-8").replace("+", "%20");
        } catch (Exception ignored) {
        }

        String path = "/Items?SearchTerm=" + encodedTerm
                + "&Recursive=true"
                + "&IncludeItemTypes=Movie,Series,MusicVideo";
        String content = request(path);
        if (content == null || content.trim().isEmpty()) {
            return Result.get().vod(list).string();
        }

        try {
            JSONArray items = new JSONObject(content).optJSONArray("Items");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject obj = items.optJSONObject(i);
                    if (obj == null) continue;

                    String id = obj.optString("Id", "").trim();
                    String name = obj.optString("Name", "").trim();
                    if (id.isEmpty() || name.isEmpty()) continue;

                    String type = obj.optString("Type", "").trim();
                    String vodId = buildVodId(id, type);
                    String pic = buildVodPic(id, obj);

                    Vod vod = new Vod();
                    vod.setVodId(vodId);
                    vod.setVodName(name);
                    vod.setVodPic(pic);
                    vod.setVodRemarks(type);
                    list.add(vod);
                }
            }
            return Result.get().vod(list).string();
        } catch (JSONException e) {
            return Result.error(e.toString());
        }
    }

    private String buildVodId(String id, String type) throws JSONException {
        JSONObject meta = new JSONObject();
        meta.put("id", id);
        meta.put("type", type);
        return meta.toString();
    }

    private String buildVodPic(String id, JSONObject obj) {
        if (embyHost == null || embyHost.isEmpty()) return "";
        JSONObject imageTags = obj.optJSONObject("ImageTags");
        String primaryTag = imageTags != null ? imageTags.optString("Primary", "").trim() : "";
        if (!primaryTag.isEmpty()) {
            return embyHost + "/Items/" + id + "/Images/Primary?maxWidth=400&tag=" + primaryTag;
        }
        return "";
    }

    private String parseCategoryTid(String tid) {
        if (tid == null) return "";
        String trimmed = tid.trim();
        if (trimmed.startsWith("{")) {
            try {
                JSONObject obj = new JSONObject(trimmed);
                String id = obj.optString("id", "").trim();
                if (!id.isEmpty()) {
                    return id;
                }
            } catch (JSONException ignored) {
            }
        }
        return trimmed;
    }

    private Vod parseMovieDetail(String base, String id, String rawVodId) throws JSONException {
        List<String> vodItems = new ArrayList<>();
        String content = request("/Items/" + id + "/PlaybackInfo?UserId=" + userId);

        if (content != null && !content.trim().isEmpty()) {
            JSONObject root = new JSONObject(content);
            String playSessionId = root.optString("PlaySessionId", "").trim();
            JSONArray sources = root.optJSONArray("MediaSources");
            if (sources != null && sources.length() > 0) {
                for (int i = 0; i < sources.length(); i++) {
                    JSONObject src = sources.optJSONObject(i);
                    if (src == null) continue;
                    String sourceId = src.optString("Id", "").trim();
                    String name = src.optString("Name", "").trim();
                    if (name.isEmpty()) {
                        name = sources.length() == 1 ? "播放" : ("版本 " + (i + 1));
                    }
                    String url = base + "/Videos/" + id + "/stream?Static=true"
                            + (sourceId.isEmpty() ? "" : "&MediaSourceId=" + sourceId)
                            + (playSessionId.isEmpty() ? "" : "&PlaySessionId=" + playSessionId);
                    vodItems.add(name.replace("#", " ") + "$" + url.replace("#", "***"));
                }
            }
        }

        if (vodItems.isEmpty()) {
            String fallbackUrl = base + "/Videos/" + id + "/stream?Static=true";
            vodItems.add("播放$" + fallbackUrl.replace("#", "***"));
        }

        Vod vod = new Vod();
        vod.setVodId(rawVodId);
        vod.setVodPlayFrom("本地");
        vod.setVodPlayUrl(TextUtils.join("#", vodItems));
        return vod;
    }

    private Vod parseSeriesDetail(String base, String seriesId, String rawVodId) throws JSONException {
        List<String> playFromList = new ArrayList<>();
        List<String> playUrlList = new ArrayList<>();

        String seasonsJson = request("/Shows/" + seriesId + "/Seasons?UserId=" + userId);
        if (seasonsJson != null && !seasonsJson.trim().isEmpty()) {
            JSONArray seasons = new JSONObject(seasonsJson).optJSONArray("Items");
            if (seasons != null) {
                for (int i = 0; i < seasons.length(); i++) {
                    JSONObject seasonObj = seasons.optJSONObject(i);
                    if (seasonObj == null) continue;
                    String seasonId = seasonObj.optString("Id", "").trim();
                    if (seasonId.isEmpty()) continue;

                    String seasonName = seasonObj.optString("Name", "").trim();
                    if (seasonName.isEmpty()) {
                        seasonName = "第" + (i + 1) + "季";
                    }

                    List<String> epItems = new ArrayList<>();
                    String epJson = request("/Shows/" + seriesId + "/Episodes?UserId=" + userId + "&SeasonId=" + seasonId);
                    if (epJson != null && !epJson.trim().isEmpty()) {
                        JSONArray episodes = new JSONObject(epJson).optJSONArray("Items");
                        if (episodes != null) {
                            for (int j = 0; j < episodes.length(); j++) {
                                JSONObject ep = episodes.optJSONObject(j);
                                if (ep == null) continue;
                                String epId = ep.optString("Id", "").trim();
                                if (epId.isEmpty()) continue;

                                int seasonNum = ep.optInt("ParentIndexNumber", 0);
                                int epNum = ep.optInt("IndexNumber", j + 1);
                                String epName = ep.optString("Name", "").trim();
                                String label = (seasonNum > 0 ? "S" + seasonNum + "E" + epNum : "第" + epNum + "集")
                                        + (epName.isEmpty() ? "" : " " + epName);
                                String url = base + "/Videos/" + epId + "/stream?Static=true";
                                epItems.add(label.replace("#", " ") + "$" + url.replace("#", "***"));
                            }
                        }
                    }

                    if (!epItems.isEmpty()) {
                        playFromList.add(seasonName.replace("$$$", " "));
                        playUrlList.add(TextUtils.join("#", epItems));
                    }
                }
            }
        }

        if (playFromList.isEmpty()) {
            List<String> epItems = new ArrayList<>();
            String epJson = request("/Shows/" + seriesId + "/Episodes?UserId=" + userId);
            if (epJson != null && !epJson.trim().isEmpty()) {
                JSONArray episodes = new JSONObject(epJson).optJSONArray("Items");
                if (episodes != null) {
                    for (int j = 0; j < episodes.length(); j++) {
                        JSONObject ep = episodes.optJSONObject(j);
                        if (ep == null) continue;
                        String epId = ep.optString("Id", "").trim();
                        if (epId.isEmpty()) continue;

                        String epName = ep.optString("Name", "").trim();
                        String label = epName.isEmpty() ? ("第" + (j + 1) + "集") : epName;
                        String url = base + "/Videos/" + epId + "/stream?Static=true";
                        epItems.add(label.replace("#", " ") + "$" + url.replace("#", "***"));
                    }
                }
            }
            if (!epItems.isEmpty()) {
                playFromList.add("本地");
                playUrlList.add(TextUtils.join("#", epItems));
            }
        }

        Vod vod = new Vod();
        vod.setVodId(rawVodId);
        vod.setVodPlayFrom(TextUtils.join("$$$", playFromList));
        vod.setVodPlayUrl(TextUtils.join("$$$", playUrlList));
        return vod;
    }

    private Vod parseMusicVideoDetail(String base, String id, String rawVodId) throws JSONException {
        String path = "/Users/" + userId + "/Items"
                + "?IncludeItemTypes=MusicVideo"
                + "&Recursive=true"
                + "&Fields=MediaSources";
        String content = request(path);

        List<JSONObject> mvList = new ArrayList<>();
        if (content != null && !content.trim().isEmpty()) {
            JSONArray items = new JSONObject(content).optJSONArray("Items");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject mv = items.optJSONObject(i);
                    if (mv != null && !mv.optString("Id", "").trim().isEmpty()) {
                        mvList.add(mv);
                    }
                }
            }
        }

        if (mvList.isEmpty()) {
            return parseMovieDetail(base, id, rawVodId);
        }

        // 1. 默认排序：当前 id 放第一位，其余按名称升序
        List<JSONObject> byName = new ArrayList<>();
        JSONObject currentMv = null;
        for (JSONObject mv : mvList) {
            String mvId = mv.optString("Id", "").trim();
            if (mvId.equals(id) && currentMv == null) {
                currentMv = mv;
            } else {
                byName.add(mv);
            }
        }
        byName.sort((a, b) -> a.optString("Name", "").compareToIgnoreCase(b.optString("Name", "")));
        if (currentMv != null) {
            byName.add(0, currentMv);
        }

        // 2. 画质排序：按 MediaSources[0].Size 降序
        List<JSONObject> bySize = new ArrayList<>(mvList);
        bySize.sort((a, b) -> Long.compare(extractMediaSize(b), extractMediaSize(a)));

        // 3. 随机排序：彻底打乱
        List<JSONObject> byRandom = new ArrayList<>(mvList);
        java.util.Collections.shuffle(byRandom);

        List<String> playFromList = new ArrayList<>();
        List<String> playUrlList = new ArrayList<>();

        playFromList.add("默认列表");
        playUrlList.add(buildMvPlayUrl(base, byName));

        playFromList.add("画质优先");
        playUrlList.add(buildMvPlayUrl(base, bySize));

        playFromList.add("随机");
        playUrlList.add(buildMvPlayUrl(base, byRandom));

        Vod vod = new Vod();
        vod.setVodId(rawVodId);
        vod.setVodPlayFrom(TextUtils.join("$$$", playFromList));
        vod.setVodPlayUrl(TextUtils.join("$$$", playUrlList));
        return vod;
    }

    private long extractMediaSize(JSONObject item) {
        JSONArray sources = item.optJSONArray("MediaSources");
        if (sources != null && sources.length() > 0) {
            JSONObject src = sources.optJSONObject(0);
            if (src != null) {
                return src.optLong("Size", 0L);
            }
        }
        return 0L;
    }

    private String buildMvPlayUrl(String base, List<JSONObject> items) {
        List<String> vodItems = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            JSONObject mv = items.get(i);
            String mvId = mv.optString("Id", "").trim();
            String name = mv.optString("Name", "").trim();
            if (name.isEmpty()) {
                name = "MV " + (i + 1);
            }
            String url = base + "/Videos/" + mvId + "/stream?Static=true";
            vodItems.add(name.replace("#", " ") + "$" + url.replace("#", "***"));
        }
        return TextUtils.join("#", vodItems);
    }

    private String formatTicks(long ticks) {
        if (ticks <= 0) return "";
        long totalSeconds = ticks / 10_000_000L;
        if (totalSeconds <= 0) return "";
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;
        if (hours > 0) {
            return String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds);
    }
}
