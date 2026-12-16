package com.ff7recomp;

/**
 * Missable warnings (2.0; FF9Recomp 1.0's headline, all ports): while the story is in a stretch
 * with things that can't be had later, the panels' Auto tab lists them. Spoiler-free: only the
 * place the player is already in, never why, never a place they haven't reached.
 *
 * Keyed on the Game Moment, the story progress the field scripts test (savemap +0xBA4,
 * companion.cpp "gm"). Values from FF7 Ultima's Game Moment list
 * (github.com/maciej-trebacz/ff7-ultima src/ff7GameMoments.ts), which agrees with the speedrun
 * community's sheet; the items from the well-known missable lists (almarsguides, jegged),
 * checked against ff7tk's field item conditions. A stretch runs from `from` (inclusive) to
 * `to` (exclusive): where the place closes for good. Left out on purpose: Aeris's gear and
 * manual (naming the deadline would spoil the story), the piano tune (needs the reason), and
 * shop stock (no place to tie it to).
 */
final class Missables {
    static final class Stretch {
        final int from, to;
        final String heading;
        final String[] things;
        String[] names = {};             // the things' names alone, for one line (DsView); none: the list only
        Stretch names(String... n) { names = n; return this; }
        Stretch(int from, int to, String heading, String... things) {
            this.from = from; this.to = to; this.heading = heading; this.things = things;
        }
    }

    static final Stretch[] ALL = {
        new Stretch(260, 332, "Before you leave the Shinra Building:",
                "Elemental materia, 62nd floor (after the password puzzle)",
                "Coupons A, B and C on the 63rd floor: trade them in on the same floor",
                "Enemy Skill materia, in the lab upstairs")
                .names("Elemental materia", "Enemy Skill materia", "Coupons A, B, C"),
        new Stretch(403, 409, "Before you leave Junon:",
                "The prizes for the parade and for the send-off drill (one try each)")
                .names("Parade and send-off prizes"),
        new Stretch(409, 422, "Before you leave the ship:",
                "Ifrit materia: pick it up on the deck right after the fight there")
                .names("Ifrit materia"),
        new Stretch(463, 469, "Before the race at the Gold Saucer:",
                "Ramuh materia, in the jockeys' waiting room at Chocobo Square")
                .names("Ramuh materia"),
        new Stretch(502, 523, "Before you leave Cosmo Canyon:",
                "Added Effect materia, in the cave below the canyon")
                .names("Added Effect materia"),
        new Stretch(604, 630, "Before you leave the Temple of the Ancients:",
                "Morph materia, Luck Plus and the Princess Guard inside the temple",
                "Bahamut materia, guarded deep inside")
                .names("Bahamut materia", "Morph materia", "Luck Plus", "Princess Guard"),
        new Stretch(677, 770, "On your way north:",
                "In the crater ahead: MP Turbo and Neo Bahamut materia and the Poison Ring",
                "The Earth Mallet, dropped by an enemy in the crater")
                .names("MP Turbo", "Neo Bahamut", "Poison Ring", "Earth Mallet"),
        new Stretch(1102, 1118, "Before you leave Mideel:",
                "Ultima materia, from the event at North Corel",
                "The Huge Materia at North Corel and at Fort Condor",
                "Curse Ring: an errand in Mideel")
                .names("Ultima materia", "Huge Materia", "Curse Ring"),
        new Stretch(1250, 1299, "Before you leave Junon:",
                "In the underwater reactor: Battle Trumpet, Scimitar and Leviathan Scales",
                "The Huge Materia aboard the submarine")
                .names("Huge Materia", "Battle Trumpet", "Scimitar", "Leviathan Scales"),
        new Stretch(1308, 1318, "Before you leave the rocket:",
                "The Huge Materia aboard the rocket")
                .names("Huge Materia"),
        new Stretch(1598, 1610, "Before you leave Midgar:",
                "In the Shinra Building: HP Shout, Grow Lance, a Mind Source and a Speed Source",
                "Along the way: Aegis Armlet, Starlight Phone and Max Ray",
                "Missing Score, on the stairs (with Barret in the party)",
                "The last Turtle's Paradise flyer")
                .names("Aegis Armlet", "Starlight Phone", "Max Ray", "HP Shout", "Grow Lance", "Mind Source", "Speed Source", "Missing Score", "Turtle's Paradise flyer"),
        new Stretch(1620, 1997, "Before the bottom of the Northern Crater:",
                "Anything else in the world you still want to do or find"),
    };

    /** The stretch the story is in, or null. */
    static Stretch at(int gameMoment) {
        if (gameMoment < 0) return null;
        for (Stretch s : ALL) if (gameMoment >= s.from && gameMoment < s.to) return s;
        return null;
    }

    private Missables() { }
}
