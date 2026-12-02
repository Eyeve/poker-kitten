package ru.itmo.pokerkitten;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

@Service
@EnableScheduling
public class Game {
    private final JdbcTemplate db;
    private final SecureRandom rng = new SecureRandom();

    Game(JdbcTemplate db) {
        this.db = db;
    }

    private static long n(Object x) {
        return ((Number) x).longValue();
    }

    private static int i(Object x) {
        return ((Number) x).intValue();
    }

    private List<Map<String, Object>> seats(long table) {
        return db.queryForList("SELECT s.*,u.username FROM table_seat s JOIN app_user u ON u.id=s.user_id WHERE table_id=? ORDER BY seat_no", table);
    }

    private List<Map<String, Object>> players(long hand) {
        return db.queryForList("SELECT p.*,s.stack,u.username FROM hand_player p JOIN app_user u ON u.id=p.user_id LEFT JOIN table_seat s ON s.user_id=p.user_id WHERE hand_id=? ORDER BY seat_no", hand);
    }

    private Map<String, Object> hand(long id) {
        var rows = db.queryForList("SELECT * FROM poker_hand WHERE id=?", id);
        if (rows.isEmpty()) throw new Api.Problem(HttpStatus.NOT_FOUND, "HAND_NOT_FOUND", "Раздача не найдена");
        return rows.getFirst();
    }

    private Map<String, Object> table(long id) {
        var rows = db.queryForList("SELECT * FROM game_table WHERE id=?", id);
        if (rows.isEmpty() || !Boolean.TRUE.equals(rows.getFirst().get("is_active")))
            throw new Api.Problem(HttpStatus.NOT_FOUND, "TABLE_NOT_FOUND", "Стол не найден");
        return rows.getFirst();
    }

    private void lock(long table) {
        db.queryForMap("SELECT id FROM game_table WHERE id=? FOR UPDATE", table);
    }

    private Map<String, Object> active(long table) {
        var h = db.queryForList("SELECT * FROM poker_hand WHERE table_id=? AND finished_at IS NULL", table);
        return h.isEmpty() ? null : h.getFirst();
    }

    private static int next(List<Map<String, Object>> ps, int after) {
        return i(ps.stream().filter(p -> i(p.get("seat_no")) > after).findFirst().orElse(ps.getFirst()).get("seat_no"));
    }

    private Map<String, Object> seat(List<Map<String, Object>> ps, int no) {
        return ps.stream().filter(p -> i(p.get("seat_no")) == no).findFirst().orElseThrow();
    }

    @Transactional
    public synchronized Map<String, Object> join(long tableId, long user) {
        Map<String, Object> t = table(tableId);
        lock(tableId);
        if (!db.queryForList("SELECT 1 FROM table_seat WHERE user_id=?", user).isEmpty())
            throw Api.bad("ALREADY_SEATED", "Вы уже за столом");
        var ss = seats(tableId);
        if (ss.size() == 6) throw Api.bad("TABLE_FULL", "Мест нет");
        int buy = i(t.get("buy_in"));
        int changed = db.update("UPDATE app_user SET balance=balance-? WHERE id=? AND balance>=?", buy, user, buy);
        if (changed == 0) throw Api.bad("NOT_ENOUGH_CHIPS", "Не хватает фишек");
        int no = 1;
        while (occupied(ss, no)) no++;
        db.update("INSERT INTO table_seat(table_id,seat_no,user_id,stack) VALUES (?,?,?,?)", tableId, no, user, buy);
        if (active(tableId) == null && seats(tableId).size() >= 2) start(tableId);
        return state(tableId, user);
    }

    private boolean occupied(List<Map<String, Object>> ss, int no) {
        for (var s : ss) if (i(s.get("seat_no")) == no) return true;
        return false;
    }

    @Transactional
    public synchronized void leaveCurrent(long user) {
        var rows = db.queryForList("SELECT table_id FROM table_seat WHERE user_id=?", user);
        if (!rows.isEmpty()) leave(n(rows.getFirst().get("table_id")), user);
    }

    @Transactional
    public synchronized Map<String, Object> leave(long tableId, long user) {
        table(tableId);
        lock(tableId);
        var rows = db.queryForList("SELECT * FROM table_seat WHERE table_id=? AND user_id=?", tableId, user);
        if (rows.isEmpty()) throw Api.bad("NOT_SEATED", "Вы не сидите за этим столом");
        if (active(tableId) != null)
            db.update("UPDATE table_seat SET leave_after_hand=true WHERE table_id=? AND user_id=?", tableId, user);
        else release(tableId, user);
        return Map.of("deferred", active(tableId) != null);
    }

    private void release(long tableId, long user) {
        db.update("UPDATE app_user SET balance=balance+(SELECT stack FROM table_seat WHERE table_id=? AND user_id=?) WHERE id=?", tableId, user, user);
        db.update("DELETE FROM table_seat WHERE table_id=? AND user_id=?", tableId, user);
    }

    private void start(long tableId) {
        var ss = seats(tableId).stream().filter(s -> i(s.get("stack")) > 0 && !Boolean.TRUE.equals(s.get("leave_after_hand"))).toList();
        if (ss.size() < 2) return;
        var t = table(tableId);
        int dealer;
        var previous = db.queryForList("SELECT dealer_seat FROM poker_hand WHERE table_id=? ORDER BY id DESC LIMIT 1", tableId);
        dealer = previous.isEmpty() ? i(ss.getFirst().get("seat_no")) : next(ss, i(previous.getFirst().get("dealer_seat")));
        Long hand = db.queryForObject("INSERT INTO poker_hand(table_id,dealer_seat,min_raise) VALUES (?,?,?) RETURNING id", Long.class, tableId, dealer, i(t.get("big_blind")));
        for (var s : ss)
            db.update("INSERT INTO hand_player(hand_id,user_id,seat_no,starting_stack) VALUES (?,?,?,?)", hand, s.get("user_id"), s.get("seat_no"), s.get("stack"));
        List<String> deck = new ArrayList<>();
        for (char rank : "23456789TJQKA".toCharArray())
            for (char suit : "SHDC".toCharArray()) deck.add("" + rank + suit);
        Collections.shuffle(deck, rng);
        for (int p = 0; p < 52; p++)
            db.update("INSERT INTO hand_card(hand_id,draw_position,card_code) VALUES (?,?,?)", hand, p + 1, deck.get(p));
        int pos = 1;
        for (int round = 1; round <= 2; round++)
            for (var s : ss)
                db.update("UPDATE hand_card SET owner_user_id=?,hole_position=? WHERE hand_id=? AND draw_position=?", s.get("user_id"), round, hand, pos++);
        for (int board = 1; board <= 5; board++)
            db.update("UPDATE hand_card SET board_position=? WHERE hand_id=? AND draw_position=?", board, hand, pos++);
        int sb = ss.size() == 2 ? dealer : next(ss, dealer);
        int bb = next(ss, sb);
        blind(hand, seat(ss, sb), Math.min(i(t.get("small_blind")), i(seat(ss, sb).get("stack"))), "SMALL_BLIND");
        blind(hand, seat(ss, bb), Math.min(i(t.get("big_blind")), i(seat(ss, bb).get("stack"))), "BIG_BLIND");
        int bet = db.queryForObject("SELECT max(street_bet) FROM hand_player WHERE hand_id=?", Integer.class, hand);
        int turn = ss.size() == 2 ? dealer : next(ss, bb);
        db.update("UPDATE poker_hand SET current_bet=?,turn_seat=?,turn_deadline_at=now()+interval '20 seconds' WHERE id=?", bet, turn, hand);
        skipUnable(hand);
    }

    private void blind(long hand, Map<String, Object> s, int amount, String kind) {
        if (amount <= 0) return;
        long user = n(s.get("user_id"));
        db.update("UPDATE table_seat SET stack=stack-? WHERE user_id=?", amount, user);
        db.update("UPDATE hand_player SET contributed=contributed+?,street_bet=street_bet+?,all_in=(starting_stack=contributed+?) WHERE hand_id=? AND user_id=?", amount, amount, amount, hand, user);
        db.update("UPDATE poker_hand SET pot=pot+? WHERE id=?", amount, hand);
        db.update("INSERT INTO hand_action(hand_id,user_id,street,action_kind,origin,amount) VALUES (?,?,'PREFLOP',?,'SYSTEM',?)", hand, user, kind, amount);
    }

    public Map<String, Object> state(long tableId, long user) {
        Map<String, Object> t = table(tableId);
        var ss = seats(tableId);
        Map<String, Object> h = active(tableId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("table", t);
        out.put("seats", ss);
        out.put("hand", h == null ? null : publicHand(h));
        out.put("mySeat", ss.stream().filter(s -> n(s.get("user_id")) == user).findFirst().orElse(null));
        if (h != null) {
            long hid = n(h.get("id"));
            var ps = players(hid);
            out.put("players", ps);
            out.put("board", db.queryForList("SELECT card_code FROM hand_card WHERE hand_id=? AND board_position BETWEEN 1 AND ? ORDER BY board_position", hid, boardCount((String) h.get("phase"))).stream().map(m -> m.get("card_code")).toList());
            out.put("hole", db.queryForList("SELECT card_code FROM hand_card WHERE hand_id=? AND owner_user_id=? ORDER BY hole_position", hid, user).stream().map(m -> m.get("card_code")).toList());
            out.put("actions", actions(h, ps, user));
            var mine = ps.stream().filter(p -> n(p.get("user_id")) == user).findFirst();
            if (mine.isPresent()) {
                int own = i(mine.get().get("street_bet")), stack = i(mine.get().get("stack"));
                int maximum = own + stack;
                int minimum = i(h.get("current_bet")) + i(h.get("min_raise"));
                out.put("minRaiseTo", Math.min(minimum, maximum));
                out.put("maxRaiseTo", maximum);
            }
        } else {
            var last = db.queryForList("SELECT id,pot,finished_at FROM poker_hand WHERE table_id=? AND finished_at IS NOT NULL ORDER BY id DESC LIMIT 1", tableId);
            if (last.isEmpty()) out.put("lastResult", null);
            else {
                long hid = n(last.getFirst().get("id"));
                var result = new LinkedHashMap<>(last.getFirst());
                var resultPlayers = db.queryForList("SELECT p.user_id,u.username,p.seat_no,p.contributed,p.payout,p.folded FROM hand_player p JOIN app_user u ON u.id=p.user_id WHERE hand_id=? ORDER BY seat_no", hid);
                boolean showdown = resultPlayers.stream().filter(p -> !Boolean.TRUE.equals(p.get("folded"))).count() > 1;
                result.put("players", resultPlayers);
                int shown = showdown ? 5 : lastStreetBoard(hid);
                result.put("board", db.queryForList("SELECT card_code FROM hand_card WHERE hand_id=? AND board_position BETWEEN 1 AND ? ORDER BY board_position", hid, shown).stream().map(m -> m.get("card_code")).toList());
                result.put("shownCards", showdown ? db.queryForList("SELECT c.owner_user_id,c.card_code FROM hand_card c JOIN hand_player p ON p.hand_id=c.hand_id AND p.user_id=c.owner_user_id WHERE c.hand_id=? AND NOT p.folded ORDER BY c.owner_user_id,c.hole_position", hid) : List.of());
                if (showdown) for (var p : resultPlayers)
                    if (!Boolean.TRUE.equals(p.get("folded"))) {
                        long playerId = n(p.get("user_id"));
                        var cards = db.queryForList("SELECT card_code FROM hand_card WHERE hand_id=? AND (owner_user_id=? OR board_position IS NOT NULL) ORDER BY draw_position", hid, playerId).stream().map(m -> (String) m.get("card_code")).toList();
                        p.put("combination", HandRank.best(cards).categoryName());
                    }
                out.put("lastResult", result);
            }
        }
        return out;
    }

    private Map<String, Object> publicHand(Map<String, Object> h) {
        var result = new LinkedHashMap<>(h);
        return result;
    }

    private int lastStreetBoard(long handId) {
        var rows = db.queryForList("SELECT street FROM hand_action WHERE hand_id=? ORDER BY id DESC LIMIT 1", handId);
        return rows.isEmpty() ? 0 : boardCount((String) rows.getFirst().get("street"));
    }

    private int boardCount(String phase) {
        return switch (phase) {
            case "FLOP" -> 3;
            case "TURN" -> 4;
            case "RIVER", "SHOWDOWN", "FINISHED" -> 5;
            default -> 0;
        };
    }

    private List<String> actions(Map<String, Object> h, List<Map<String, Object>> ps, long user) {
        if (h.get("turn_seat") == null) return List.of();
        var mine = ps.stream().filter(p -> n(p.get("user_id")) == user).findFirst();
        if (mine.isEmpty() || i(mine.get().get("seat_no")) != i(h.get("turn_seat"))) return List.of();
        int need = i(h.get("current_bet")) - i(mine.get().get("street_bet"));
        int stack = mine.get().get("stack") == null ? 0 : i(mine.get().get("stack"));
        List<String> a = new ArrayList<>();
        a.add("FOLD");
        a.add(need == 0 ? "CHECK" : "CALL");
        if (stack > need) a.add(need == 0 ? "BET" : "RAISE");
        return a;
    }

    @Transactional
    public synchronized Map<String, Object> action(long id, long user, Api.Move move) {
        Map<String, Object> h = hand(id);
        long tableId = n(h.get("table_id"));
        lock(tableId);
        h = hand(id);
        if (h.get("finished_at") != null || h.get("turn_seat") == null)
            throw Api.bad("HAND_FINISHED", "Раздача уже закончилась");
        if (((Timestamp) h.get("turn_deadline_at")).toInstant().isBefore(Instant.now()))
            throw Api.bad("TURN_EXPIRED", "Время хода истекло");
        var ps = players(id);
        var mine = ps.stream().filter(p -> n(p.get("user_id")) == user).findFirst().orElseThrow(() -> Api.bad("NOT_IN_HAND", "Вы не участвуете в раздаче"));
        if (i(mine.get("seat_no")) != i(h.get("turn_seat")))
            throw Api.bad("NOT_YOUR_TURN", "Сейчас ход другого игрока");
        apply(h, mine, move, "PLAYER");
        advance(id, i(mine.get("seat_no")));
        return state(tableId, user);
    }

    private void apply(Map<String, Object> h, Map<String, Object> p, Api.Move m, String origin) {
        long id = n(h.get("id")), user = n(p.get("user_id"));
        String type = m.type();
        int bet = i(h.get("current_bet")), own = i(p.get("street_bet")), need = bet - own, stack = p.get("stack") == null ? 0 : i(p.get("stack"));
        int amount = 0;
        if (type == null) throw Api.bad("BAD_ACTION", "Выберите действие");
        switch (type) {
            case "FOLD" -> db.update("UPDATE hand_player SET folded=true WHERE hand_id=? AND user_id=?", id, user);
            case "CHECK" -> {
                if (need != 0) throw Api.bad("BAD_ACTION", "Нужно уравнять ставку");
            }
            case "CALL" -> {
                if (need <= 0) throw Api.bad("BAD_ACTION", "Уравнивать нечего");
                amount = Math.min(need, stack);
            }
            case "BET", "RAISE" -> {
                if ((type.equals("BET") && bet != 0) || (type.equals("RAISE") && bet == 0) || m.raiseTo() == null)
                    throw Api.bad("BAD_ACTION", "Недопустимая ставка");
                amount = m.raiseTo() - own;
                int increase = m.raiseTo() - bet;
                if (amount <= 0 || amount > stack || increase <= 0 || (increase < i(h.get("min_raise")) && amount < stack))
                    throw Api.bad("BAD_ACTION", "Проверьте размер ставки");
                db.update("UPDATE poker_hand SET current_bet=?,min_raise=? WHERE id=?", m.raiseTo(), Math.max(increase, i(h.get("min_raise"))), id);
            }
            default -> throw Api.bad("BAD_ACTION", "Неизвестное действие");
        }
        if (amount > 0) {
            db.update("UPDATE table_seat SET stack=stack-? WHERE user_id=?", amount, user);
            db.update("UPDATE hand_player SET contributed=contributed+?,street_bet=street_bet+?,all_in=(starting_stack=contributed+?) WHERE hand_id=? AND user_id=?", amount, amount, amount, id, user);
            db.update("UPDATE poker_hand SET pot=pot+? WHERE id=?", amount, id);
        }
        db.update("INSERT INTO hand_action(hand_id,user_id,street,action_kind,origin,amount) VALUES (?,?,?,?,?,?)", id, user, h.get("phase"), type, origin, amount);
    }

    private void skipUnable(long id) {
        Map<String, Object> h = hand(id);
        if (h.get("turn_seat") != null) {
            var ps = players(id);
            var p = seat(ps, i(h.get("turn_seat")));
            if (Boolean.TRUE.equals(p.get("all_in"))) advance(id, i(p.get("seat_no")));
        }
    }

    private void advance(long id, int after) {
        Map<String, Object> h = hand(id);
        var ps = players(id);
        var live = ps.stream().filter(p -> !Boolean.TRUE.equals(p.get("folded"))).toList();
        if (live.size() == 1) {
            settle(id);
            return;
        }
        String street = (String) h.get("phase");
        var log = db.queryForList("SELECT user_id,action_kind FROM hand_action WHERE hand_id=? AND street=? ORDER BY id", id, street);
        Set<Long> acted = new HashSet<>();
        for (var row : log) {
            String kind = (String) row.get("action_kind");
            if (kind.equals("BET") || kind.equals("RAISE")) acted.clear();
            if (!kind.endsWith("BLIND")) acted.add(n(row.get("user_id")));
        }
        int bet = i(h.get("current_bet"));
        var pending = live.stream().filter(p -> !Boolean.TRUE.equals(p.get("all_in")) && (i(p.get("street_bet")) < bet || !acted.contains(n(p.get("user_id"))))).toList();
        if (!pending.isEmpty()) {
            int turn = next(pending, after);
            db.update("UPDATE poker_hand SET turn_seat=?,turn_deadline_at=now()+interval '20 seconds' WHERE id=?", turn, id);
            return;
        }
        if (street.equals("RIVER")) {
            settle(id);
            return;
        }
        String next = switch (street) {
            case "PREFLOP" -> "FLOP";
            case "FLOP" -> "TURN";
            default -> "RIVER";
        };
        db.update("UPDATE hand_player SET street_bet=0 WHERE hand_id=?", id);
        db.update("UPDATE poker_hand SET phase=?,current_bet=0,min_raise=(SELECT big_blind FROM game_table WHERE id=table_id),turn_seat=NULL,turn_deadline_at=NULL WHERE id=?", next, id);
        var eligible = live.stream().filter(p -> !Boolean.TRUE.equals(p.get("all_in"))).toList();
        if (eligible.size() < 2) {
            settle(id);
            return;
        }
        int dealer = i(h.get("dealer_seat")), turn = next(eligible, dealer);
        db.update("UPDATE poker_hand SET turn_seat=?,turn_deadline_at=now()+interval '20 seconds' WHERE id=?", turn, id);
    }

    private void settle(long id) {
        Map<String, Object> h = hand(id);
        var ps = players(id);
        int dealer = i(h.get("dealer_seat"));
        List<Integer> levels = ps.stream().map(p -> i(p.get("contributed"))).filter(v -> v > 0).distinct().sorted().toList();
        int previous = 0;
        Map<Long, Integer> awards = new HashMap<>();
        for (int level : levels) {
            var involved = ps.stream().filter(p -> i(p.get("contributed")) >= level).toList();
            int pot = (level - previous) * involved.size();
            previous = level;
            var candidates = involved.stream().filter(p -> !Boolean.TRUE.equals(p.get("folded"))).toList();
            if (candidates.isEmpty() && involved.size() == 1) candidates = involved;
            if (candidates.isEmpty()) throw new IllegalStateException("Нет победителя банка");
            List<Map<String, Object>> winners;
            if (candidates.size() == 1) winners = candidates;
            else {
                Map<Long, HandRank> ranks = new HashMap<>();
                for (var p : candidates) {
                    long user = n(p.get("user_id"));
                    var cards = db.queryForList("SELECT card_code FROM hand_card WHERE hand_id=? AND (owner_user_id=? OR board_position IS NOT NULL) ORDER BY draw_position", id, user).stream().map(x -> (String) x.get("card_code")).toList();
                    ranks.put(user, HandRank.best(cards));
                }
                HandRank best = Collections.max(ranks.values());
                winners = candidates.stream().filter(p -> ranks.get(n(p.get("user_id"))).compareTo(best) == 0).toList();
            }
            int each = pot / winners.size(), extra = pot % winners.size();
            var ordered = new ArrayList<>(winners);
            ordered.sort(Comparator.comparingInt(p -> (i(p.get("seat_no")) - dealer + 6) % 6));
            for (var p : ordered) awards.merge(n(p.get("user_id")), each + (extra-- > 0 ? 1 : 0), Integer::sum);
        }
        for (var entry : awards.entrySet()) {
            db.update("UPDATE hand_player SET payout=? WHERE hand_id=? AND user_id=?", entry.getValue(), id, entry.getKey());
            db.update("UPDATE table_seat SET stack=stack+? WHERE user_id=?", entry.getValue(), entry.getKey());
        }
        db.update("UPDATE poker_hand SET phase='FINISHED',finished_at=now(),turn_seat=NULL,turn_deadline_at=NULL WHERE id=?", id);
        for (var s : seats(n(h.get("table_id"))))
            if (Boolean.TRUE.equals(s.get("leave_after_hand")) || i(s.get("stack")) == 0)
                release(n(h.get("table_id")), n(s.get("user_id")));
    }

    @Scheduled(fixedDelay = 1000)
    @Transactional
    public synchronized void timeouts() {
        var expired = db.queryForList("SELECT id,table_id,turn_seat FROM poker_hand WHERE finished_at IS NULL AND turn_deadline_at<now()");
        for (var e : expired) {
            long id = n(e.get("id"));
            lock(n(e.get("table_id")));
            var h = hand(id);
            if (h.get("turn_seat") == null || ((Timestamp) h.get("turn_deadline_at")).toInstant().isAfter(Instant.now()))
                continue;
            var p = seat(players(id), i(h.get("turn_seat")));
            apply(h, p, new Api.Move("FOLD", null), "SYSTEM");
            advance(id, i(p.get("seat_no")));
        }
        var ready = db.queryForList("SELECT t.id FROM game_table t WHERE NOT EXISTS (SELECT 1 FROM poker_hand h WHERE h.table_id=t.id AND h.finished_at IS NULL) AND (SELECT count(*) FROM table_seat s WHERE s.table_id=t.id AND s.stack>0 AND NOT s.leave_after_hand)>=2 AND (SELECT max(finished_at) FROM poker_hand h WHERE h.table_id=t.id)<now()-interval '5 seconds'");
        for (var t : ready) {
            long tableId = n(t.get("id"));
            lock(tableId);
            if (active(tableId) == null) start(tableId);
        }
    }
}
