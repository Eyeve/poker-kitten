package ru.itmo.pokerkitten;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HandRankTest {
    @Test
    void wheelStraightLosesToSixHighStraight() {
        var wheel = HandRank.best(List.of("AS", "2H", "3D", "4C", "5S", "KD", "QH"));
        var six = HandRank.best(List.of("2S", "3H", "4D", "5C", "6S", "KD", "QH"));
        assertTrue(six.compareTo(wheel) > 0);
    }

    @Test
    void fullHouseBeatsFlush() {
        var house = HandRank.best(List.of("AH", "AS", "AD", "KC", "KS", "2H", "3D"));
        var flush = HandRank.best(List.of("2H", "5H", "8H", "TH", "KH", "3D", "4S"));
        assertTrue(house.compareTo(flush) > 0);
    }

    @Test
    void sameBoardIsTie() {
        var first = HandRank.best(List.of("AS", "KS", "QS", "JS", "TS", "2D", "3D"));
        var second = HandRank.best(List.of("AS", "KS", "QS", "JS", "TS", "4D", "5D"));
        assertEquals(0, first.compareTo(second));
    }
}
