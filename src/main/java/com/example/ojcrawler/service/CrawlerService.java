package com.example.ojcrawler.service;

import com.example.ojcrawler.config.LoginProperties;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Service;

import java.io.FileOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class CrawlerService {

    private static final String BASE_URL = "http://oj.daimayuan.top";
    private final LoginProperties props;

    public CrawlerService(LoginProperties props) {
        this.props = props;
    }

    public void run(String... args) {
        try {
            Map<String, Map<Integer, String>> data = crawl();
            writeExcel(data);
        } catch (IOException e) {
            throw new RuntimeException("Failed to crawl data", e);
        }
    }

    private Map<String, String> login(Map<String, String> cookies) throws IOException {
        // Initial GET to retrieve session cookies and CSRF token
        Connection.Response loginPage = Jsoup.connect(BASE_URL + "/login")
                .method(Connection.Method.GET)
                .execute();
        cookies.putAll(loginPage.cookies());

        // Extract CSRF token (_token) from the login page
        String token = "";
        try {
            Document loginDoc = loginPage.parse();
            Element tokenEl = loginDoc.selectFirst("input[name=_token]");
            if (tokenEl != null) {
                token = tokenEl.attr("value");
            }
            if (token.isEmpty()) {
                // 有些页面把 token 写在 meta 标签里
                Element meta = loginDoc.selectFirst("meta[name=csrf-token]");
                if (meta != null) {
                    token = meta.attr("content");
                }
            }
            if (token.isEmpty()) {
                // 尝试从内联脚本里解析变量，如 var uoj_token = "..."; 或 _token: '...'
                Pattern p = Pattern.compile("(?:uoj_token|_token)\\s*[:=]\\s*[\\\"']([A-Za-z0-9_-]{20,})[\\\"']");
                for (Element script : loginDoc.select("script")) {
                    Matcher m = p.matcher(script.html());
                    if (m.find()) {
                        token = m.group(1);
                        break;
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // Perform login with username, password and extracted _token
        Connection.Response afterLogin = Jsoup.connect(BASE_URL + "/login")
                .cookies(cookies)
                .data("_token", token)
                .data("login", "")
                .data("username", props.getUsername())
//                .data("password", md5Hex(props.getPassword()))
                .data("password", props.getPassword())
                .data("danger", "false")
                .method(Connection.Method.POST)
                .followRedirects(true)
                .execute();

        cookies.putAll(afterLogin.cookies());
        return cookies;
    }

    /**
     * Calculate MD5 hash of given string and return lowercase hex representation.
     */
    private static String md5Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(input.getBytes());
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b & 0xff));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("MD5 algorithm not available", e);
        }
    }

    private List<String> fetchTargetContests(Map<String, String> cookies) throws IOException {
        Document doc = Jsoup.connect(BASE_URL + "/contests").cookies(cookies).get();
        Elements tables = doc.select("div.uoj-content div.table-responsive");
        if (tables.size() < 2) {
            return Collections.emptyList();
        }
        Element secondTable = tables.get(1);
        Elements anchors = secondTable.select("tbody tr a:contains(2025 超新星战队 B 队暑假集训)");

        List<String> links = new ArrayList<>();
        for (Element a : anchors) {
            links.add(a.absUrl("href"));
        }
        System.out.println("Found contests: " + links.size());
        return links;
    }

    private Map<String, String> parseStandings(String standingsUrl, Map<String, String> cookies) throws IOException {
        Document doc = Jsoup.connect(standingsUrl).cookies(cookies).get();

        // 1. 尝试直接解析已渲染好的表格
        Map<String, String> results = new HashMap<>();
        Elements rows = doc.select("table tbody tr");
        for (Element row : rows) {
            Element userEl = row.selectFirst("a.uoj-username");
            Element scoreEl = row.selectFirst("span.uoj-score");
            if (userEl != null && scoreEl != null) {
                results.put(userEl.text(), scoreEl.text());
            }
        }

        // 2. 若表格为空，则从脚本变量 standings 中提取
        if (results.isEmpty()) {
            results = parseStandingsFromScript(doc);
        }
        return results;
    }

    /**
     * 从页面内联脚本里的 "standings=[...]" 数组提取用户名与总分。
     */
    private Map<String, String> parseStandingsFromScript(Document doc) {
        Map<String, String> res = new HashMap<>();
        String html = doc.html();
        // 每个条目形如 [score, ..., ["username", ...]
        Pattern rowPat = Pattern.compile("\\[\\s*(\\d+)\\s*,[^\\[]*?\\[\"([^\"]+)\"");
        Matcher rowMat = rowPat.matcher(html);
        while (rowMat.find()) {
            String score = rowMat.group(1);
            String username = rowMat.group(2);
            res.put(username, score);
        }
        return res;
    }

    private Map<String, Map<Integer, String>> crawl() throws IOException {
        Map<String, String> cookies = new HashMap<>();
        cookies = login(cookies);

        List<String> contests = fetchTargetContests(cookies);
        Map<String, Map<Integer, String>> aggregated = new LinkedHashMap<>();

        int day = contests.size();
        for (String contestUrl : contests) {
            String standingsUrl = contestUrl.endsWith("/") ? contestUrl + "standings" : contestUrl + "/standings";
            Map<String, String> standings = parseStandings(standingsUrl, cookies);

            for (Map.Entry<String, String> entry : standings.entrySet()) {
                aggregated.computeIfAbsent(entry.getKey(), k -> new HashMap<>()).put(day, entry.getValue());
            }
            day--;
        }
        return aggregated;
    }

    private void writeExcel(Map<String, Map<Integer, String>> data) throws IOException {
        Workbook wb = new XSSFWorkbook();
        Sheet sheet = wb.createSheet("Standings");

        // Header
        Row header = sheet.createRow(0);
        header.createCell(0).setCellValue("Username");
        int maxDay = data.values().stream().flatMap(m -> m.keySet().stream()).max(Integer::compareTo).orElse(0);
        for (int d = 1; d <= maxDay; d++) {
            header.createCell(d).setCellValue("Day" + d);
        }
        // H 列标题
        header.createCell(maxDay+1).setCellValue("Total");

        // 将数据转为列表并按总分降序排序
        List<Map.Entry<String, Map<Integer, String>>> rowsList = new ArrayList<>(data.entrySet());
        rowsList.sort((a, b) -> {
            int sumA = a.getValue().values().stream().mapToInt(v -> parseIntSafe(v)).sum();
            int sumB = b.getValue().values().stream().mapToInt(v -> parseIntSafe(v)).sum();
            return Integer.compare(sumB, sumA);
        });

        int rowNum = 1;
        for (Map.Entry<String, Map<Integer, String>> entry : rowsList) {
            Row row = sheet.createRow(rowNum++);
            row.createCell(0).setCellValue(entry.getKey());
            for (Map.Entry<Integer, String> score : entry.getValue().entrySet()) {
                int colIdx = score.getKey();
                String valStr = score.getValue();
                try {
                    double val = Double.parseDouble(valStr);
                    row.createCell(colIdx).setCellValue(val);
                } catch (NumberFormatException e) {
                    row.createCell(colIdx).setCellValue(valStr);
                }
            }
            // 在 H 列写 SUM(Bx:Gx)
            int excelRow = row.getRowNum() + 1; // Excel rows are 1-based
            String formula = String.format("SUM(B%d:H%d)", excelRow, excelRow);
            row.createCell(maxDay+1).setCellFormula(formula);
        }

        // 设置自动过滤器（包含 header 至最后一行）
        sheet.setAutoFilter(new org.apache.poi.ss.util.CellRangeAddress(0, rowNum - 1, 0, maxDay+1));

        try (FileOutputStream fos = new FileOutputStream(props.getExcelPath())) {
            wb.write(fos);
        }
        wb.close();
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
} 