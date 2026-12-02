package ru.itmo.pokerkitten;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;

@RestController
@RequestMapping("/api")
public class Api {
    private final JdbcTemplate db;
    private final Game game;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder();
    private final SecureRandom random = new SecureRandom();

    Api(JdbcTemplate db, Game game) {
        this.db = db;
        this.game = game;
    }

    record Credentials(String username, String password) {
    }

    static class Problem extends RuntimeException {
        final HttpStatus status;
        final String code;

        Problem(HttpStatus status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }
    }

    static Problem bad(String code, String message) {
        return new Problem(HttpStatus.CONFLICT, code, message);
    }

    static long user(HttpSession s) {
        Object id = s.getAttribute("user");
        if (id == null) throw new Problem(HttpStatus.UNAUTHORIZED, "LOGIN_REQUIRED", "Нужно войти в аккаунт");
        return (Long) id;
    }

    static void csrf(HttpServletRequest request) {
        HttpSession s = request.getSession(false);
        if (s == null || !Objects.equals(s.getAttribute("csrf"), request.getHeader("X-CSRF-Token")))
            throw new Problem(HttpStatus.FORBIDDEN, "CSRF", "Обновите страницу и повторите действие");
    }

    @ExceptionHandler(Problem.class)
    ResponseEntity<Map<String, String>> problem(Problem p) {
        return ResponseEntity.status(p.status).body(Map.of("code", p.code, "message", p.getMessage()));
    }

    @ExceptionHandler(DuplicateKeyException.class)
    ResponseEntity<Map<String, String>> duplicate() {
        return ResponseEntity.status(409).body(Map.of("code", "CONFLICT", "message", "Имя или место уже занято"));
    }

    private Map<String, Object> identity(HttpSession s) {
        long id = user(s);
        Map<String, Object> me = db.queryForMap("SELECT id,username,balance,last_refill_date FROM app_user WHERE id=?", id);
        var seat = db.queryForList("SELECT table_id FROM table_seat WHERE user_id=?", id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", id);
        result.put("username", me.get("username"));
        result.put("balance", me.get("balance"));
        result.put("csrfToken", s.getAttribute("csrf"));
        result.put("seatedTableId", seat.isEmpty() ? null : seat.getFirst().get("table_id"));
        Object last = me.get("last_refill_date");
        result.put("refillAvailable", seat.isEmpty() && ((Number) me.get("balance")).intValue() < 200 && (last == null || !last.toString().equals(LocalDate.now(ZoneOffset.UTC).toString())));
        return result;
    }

    private Map<String, Object> enter(HttpServletRequest r, long id) {
        HttpSession s = r.getSession();
        r.changeSessionId();
        s.setAttribute("user", id);
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        s.setAttribute("csrf", Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
        return identity(s);
    }

    @PostMapping("/auth/register")
    Map<String, Object> register(@RequestBody Credentials c, HttpServletRequest r) {
        if (c == null || c.username() == null || !c.username().matches("[\\p{L}\\p{N}_]{3,32}") || c.password() == null || c.password().length() < 8 || c.password().getBytes(StandardCharsets.UTF_8).length > 72)
            throw new Problem(HttpStatus.BAD_REQUEST, "INVALID_CREDENTIALS", "Имя: 3-32 буквы или цифры; пароль: от 8 символов, до 72 байт");
        Long id = db.queryForObject("INSERT INTO app_user(username,password_hash) VALUES (?,?) RETURNING id", Long.class, c.username(), passwords.encode(c.password()));
        return enter(r, id);
    }

    @PostMapping("/auth/login")
    Map<String, Object> login(@RequestBody Credentials c, HttpServletRequest r) {
        if (c == null) throw new Problem(HttpStatus.BAD_REQUEST, "INVALID_CREDENTIALS", "Введите имя и пароль");
        var users = db.queryForList("SELECT id,password_hash FROM app_user WHERE lower(username)=lower(?)", c.username() == null ? "" : c.username());
        if (users.isEmpty() || !passwords.matches(c.password() == null ? "" : c.password(), (String) users.getFirst().get("password_hash")))
            throw new Problem(HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS", "Неверное имя или пароль");
        return enter(r, ((Number) users.getFirst().get("id")).longValue());
    }

    @PostMapping("/auth/logout")
    Map<String, Object> logout(HttpServletRequest r) {
        csrf(r);
        long id = user(r.getSession());
        game.leaveCurrent(id);
        r.getSession().invalidate();
        return Map.of("ok", true);
    }

    @GetMapping("/me")
    Map<String, Object> me(HttpSession s) {
        return identity(s);
    }

    @GetMapping("/tables")
    List<Map<String, Object>> tables() {
        return db.queryForList("SELECT t.id,t.name,t.small_blind,t.big_blind,t.buy_in,count(s.user_id) AS occupied FROM game_table t LEFT JOIN table_seat s ON s.table_id=t.id WHERE t.is_active GROUP BY t.id ORDER BY t.id");
    }

    @PostMapping("/tables/{id}/join")
    Map<String, Object> join(@PathVariable("id") long id, HttpServletRequest r) {
        csrf(r);
        return game.join(id, user(r.getSession()));
    }

    @PostMapping("/tables/{id}/leave")
    Map<String, Object> leave(@PathVariable("id") long id, HttpServletRequest r) {
        csrf(r);
        return game.leave(id, user(r.getSession()));
    }

    @GetMapping("/tables/{id}/state")
    Map<String, Object> state(@PathVariable("id") long id, HttpSession s) {
        return game.state(id, user(s));
    }

    record Move(String type, Integer raiseTo) {
    }

    @PostMapping("/hands/{id}/actions")
    Map<String, Object> action(@PathVariable("id") long id, @RequestBody Move m, HttpServletRequest r) {
        csrf(r);
        if (m == null) throw new Problem(HttpStatus.BAD_REQUEST, "BAD_ACTION", "Выберите действие");
        return game.action(id, user(r.getSession()), m);
    }

    @GetMapping("/me/hands")
    List<Map<String, Object>> history(HttpSession s) {
        return db.queryForList("SELECT h.id,h.finished_at,t.name AS table_name,p.contributed,p.payout,p.payout-p.contributed AS delta FROM hand_player p JOIN poker_hand h ON h.id=p.hand_id JOIN game_table t ON t.id=h.table_id WHERE p.user_id=? AND h.finished_at IS NOT NULL ORDER BY h.finished_at DESC LIMIT 20", user(s));
    }

    @PostMapping("/me/refill")
    Map<String, Object> refill(HttpServletRequest r) {
        csrf(r);
        long id = user(r.getSession());
        int n = db.update("UPDATE app_user SET balance=1000,last_refill_date=? WHERE id=? AND balance<200 AND (last_refill_date IS NULL OR last_refill_date<?) AND NOT EXISTS (SELECT 1 FROM table_seat WHERE user_id=?)", LocalDate.now(ZoneOffset.UTC), id, LocalDate.now(ZoneOffset.UTC), id);
        if (n == 0) throw bad("REFILL_UNAVAILABLE", "Пополнение пока недоступно");
        return identity(r.getSession());
    }
}
