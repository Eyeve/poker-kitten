package ru.itmo.pokerkitten;

import java.util.*;

public final class HandRank implements Comparable<HandRank> {
    private final List<Integer> score;

    private HandRank(List<Integer> score) {
        this.score = score;
    }

    static int value(String card) {
        return "23456789TJQKA".indexOf(card.charAt(0)) + 2;
    }

    public static HandRank best(List<String> cards) {
        if (cards.size() < 5 || cards.size() > 7) {
            throw new IllegalArgumentException("Нужно от пяти до семи карт");
        }
        HandRank best = null;
        for (int a = 0; a < cards.size() - 4; a++)
            for (int b = a + 1; b < cards.size() - 3; b++)
                for (int c = b + 1; c < cards.size() - 2; c++)
                    for (int d = c + 1; d < cards.size() - 1; d++)
                        for (int e = d + 1; e < cards.size(); e++) {
                            List<String> combination = List.of(
                                    cards.get(a), cards.get(b), cards.get(c), cards.get(d), cards.get(e)
                            );
                            HandRank rank = five(combination);
                            if (best == null || rank.compareTo(best) > 0) best = rank;
                        }
        return best;
    }

    private static int straight(Collection<Integer> values) {
        Set<Integer> s = new HashSet<>(values);
        if (s.contains(14)) s.add(1);
        for (int high = 14; high >= 5; high--) {
            if (s.contains(high)
                    && s.contains(high - 1)
                    && s.contains(high - 2)
                    && s.contains(high - 3)
                    && s.contains(high - 4)) {
                return high;
            }
        }
        return 0;
    }

    private static HandRank five(List<String> cards) {
        Map<Integer, Integer> counts = new HashMap<>();
        List<Integer> values = new ArrayList<>();
        for (String c : cards) {
            int v = value(c);
            counts.merge(v, 1, Integer::sum);
            values.add(v);
        }
        values.sort(Comparator.reverseOrder());
        boolean flush = cards.stream().allMatch(c -> c.charAt(1) == cards.getFirst().charAt(1));
        int straight = straight(values);
        if (flush && straight > 0) return new HandRank(List.of(8, straight));
        List<Integer> groups = new ArrayList<>(counts.keySet());
        groups.sort((a, b) -> {
            int n = counts.get(b) - counts.get(a);
            return n != 0 ? n : Integer.compare(b, a);
        });
        int first = groups.getFirst();
        if (counts.get(first) == 4) return new HandRank(List.of(7, first, groups.get(1)));
        if (counts.get(first) == 3 && counts.get(groups.get(1)) == 2)
            return new HandRank(List.of(6, first, groups.get(1)));
        if (flush) return with(5, values);
        if (straight > 0) return new HandRank(List.of(4, straight));
        if (counts.get(first) == 3) return with(3, List.of(first, groups.get(1), groups.get(2)));
        if (counts.get(first) == 2 && counts.get(groups.get(1)) == 2)
            return with(2, List.of(Math.max(first, groups.get(1)), Math.min(first, groups.get(1)), groups.get(2)));
        if (counts.get(first) == 2) return with(1, groups);
        return with(0, values);
    }

    private static HandRank with(int category, List<Integer> rest) {
        List<Integer> s = new ArrayList<>();
        s.add(category);
        s.addAll(rest);
        return new HandRank(s);
    }

    public String categoryName() {
        List<String> categories = List.of(
                "Старшая карта", "Пара", "Две пары", "Тройка", "Стрит",
                "Флеш", "Фулл-хаус", "Каре", "Стрит-флеш"
        );
        return categories.get(score.getFirst());
    }

    @Override
    public int compareTo(HandRank other) {
        for (int i = 0; i < Math.min(score.size(), other.score.size()); i++) {
            int c = Integer.compare(score.get(i), other.score.get(i));
            if (c != 0) return c;
        }
        return 0;
    }
}
