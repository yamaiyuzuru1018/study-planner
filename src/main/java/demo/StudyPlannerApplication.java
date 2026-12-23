package demo;

import java.time.LocalDate;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@SpringBootApplication
@RestController
@RequestMapping("/api")
public class StudyPlannerApplication {
    private static final Map<String, List<String>> FIELDS = Map.of(
        "goals", List.of("title", "content"),
        "plans", List.of("goal_id", "title", "due_on", "status"),
        "logs", List.of("plan_id", "actual_on", "minutes", "content"),
        "resources", List.of("title", "content", "url"),
        "posts", List.of("author", "title", "content"),
        "replies", List.of("post_id", "author", "content")
    );
    private final JdbcTemplate db;

    public StudyPlannerApplication(JdbcTemplate db) { this.db = db; }
    public static void main(String[] args) { SpringApplication.run(StudyPlannerApplication.class, args); }

    @GetMapping("/{module}")
    List<Map<String, Object>> list(@PathVariable String module) {
        fields(module);
        if (module.equals("plans")) {
            return db.queryForList("SELECT p.*, (SELECT COALESCE(SUM(l.minutes),0) FROM logs l WHERE l.plan_id=p.id) AS total_minutes FROM plans p ORDER BY p.id DESC");
        }
        return db.queryForList("SELECT * FROM " + module + " ORDER BY id DESC");
    }

    @PostMapping("/{module}")
    @ResponseStatus(HttpStatus.CREATED)
    void create(@PathVariable String module, @RequestBody Map<String, Object> input) {
        var columns = fields(module);
        var values = values(columns, input);
        String markers = String.join(",", Collections.nCopies(columns.size(), "?"));
        db.update("INSERT INTO " + module + " (" + String.join(",", columns) + ") VALUES (" + markers + ")", values.toArray());
    }

    @PutMapping("/{module}/{id}")
    void edit(@PathVariable String module, @PathVariable long id, @RequestBody Map<String, Object> input) {
        var columns = editable(module);
        var args = values(columns, input);
        args.add(id);
        String assignments = String.join(",", columns.stream().map(column -> column + "=?").toList());
        affected(db.update("UPDATE " + module + " SET " + assignments + " WHERE id=?", args.toArray()));
    }

    @DeleteMapping("/{module}/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@PathVariable String module, @PathVariable long id) {
        editable(module);
        affected(db.update("DELETE FROM " + module + " WHERE id=?", id));
    }

    private List<String> fields(String module) {
        var columns = FIELDS.get(module);
        if (columns == null) throw issue(HttpStatus.NOT_FOUND, "模块不存在");
        return columns;
    }

    private List<String> editable(String module) {
        return fields(module);
    }

    private ArrayList<Object> values(List<String> columns, Map<String, Object> input) {
        var result = new ArrayList<Object>();
        for (String field : columns) {
            Object value = input.get(field);
            if (field.endsWith("_id") || field.equals("minutes")) {
                try {
                    long number = Long.parseLong(String.valueOf(value));
                    if (number > 0 && (!field.equals("minutes") || number <= 1440)) {
                        result.add(number);
                        continue;
                    }
                } catch (NumberFormatException ignored) {}
                throw issue(HttpStatus.BAD_REQUEST, "关联编号或学习分钟数无效");
            }
            if (field.endsWith("_on")) {
                try {
                    LocalDate date = LocalDate.parse(String.valueOf(value));
                    if (date.getYear() < 1000 || date.getYear() > 9999) throw new IllegalArgumentException();
                    result.add(date);
                    continue;
                } catch (RuntimeException ignored) {
                    throw issue(HttpStatus.BAD_REQUEST, "日期无效");
                }
            }
            if (field.equals("status") && !List.of("NOT_STARTED", "IN_PROGRESS", "DONE").contains(String.valueOf(value))) {
                throw issue(HttpStatus.BAD_REQUEST, "请选择计划状态");
            }
            if (field.equals("url")) {
                try {
                    URI link = URI.create(required(value, 1000));
                    if (link.getHost() == null || link.getUserInfo() != null ||
                        !List.of("http", "https").contains(link.getScheme())) throw new IllegalArgumentException();
                } catch (IllegalArgumentException failure) {
                    throw issue(HttpStatus.BAD_REQUEST, "资源须使用 HTTP 或 HTTPS 链接");
                }
            }
            int limit = switch (field) {
                case "author" -> 80;
                case "url" -> 1000;
                case "title" -> 150;
                default -> 3000;
            };
            result.add(required(value, limit));
        }
        return result;
    }

    private String required(Object value, int limit) {
        if (value instanceof String text && !text.isBlank() && text.strip().length() <= limit) return text.strip();
        throw issue(HttpStatus.BAD_REQUEST, "请输入 1 至 " + limit + " 字符");
    }

    private void affected(int count) {
        if (count == 0) throw issue(HttpStatus.NOT_FOUND, "记录不存在");
    }

    private ResponseStatusException issue(HttpStatus status, String message) { return new ResponseStatusException(status, message); }
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> error(ResponseStatusException failure) {
        return ResponseEntity.status(failure.getStatusCode()).body(Map.of("error", failure.getReason()));
    }
    @ExceptionHandler(DataIntegrityViolationException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    Map<String, String> conflict() { return Map.of("error", "记录重复、关联资料不存在，或当前资料仍被引用"); }
}
