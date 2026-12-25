package de.novaguard;

import java.util.ArrayList;
import java.util.List;

/** Baupläne für die Fake-Basen. Reine Rechnerei, ohne Server-Klassen. */
public final class BaseLayout {

    public record Cell(int x, int y, int z, String block) {
    }

    public record Plan(int width, int height, int depth, List<Cell> cells) {
    }

    private static final String[] DIRECTIONS = {"north", "east", "south", "west"};

    // Ebenen von unten nach oben; Boden und Decke kommen automatisch dazu.
    // D=Doppelkiste C=Kiste f=Ofen S=Schmelzofen t=Werkbank e=Enderkiste r=Fass s=Shulker
    // E=Zaubertisch k=Bücherregal a=Amboss w=Braustand T=Wandfackel b/B=Bett (Fuß/Kopf)
    private static final String[][][] PLANS = {
            {
                    {"WWWWWWWWW", "WDDDD.ffW", "W.......W", "Wt.....bW", "We.....BW", "WDD.CC.rW", "WWWWWWWWW"},
                    {"WWWWWWWWW", "WDDDD..TW", "W.......W", "WT.....TW", "W.......W", "WDD.....W", "WWWWWWWWW"},
                    {"WWWWWWWWW", "W.......W", "W.......W", "W.......W", "W.......W", "W.......W", "WWWWWWWWW"}
            },
            {
                    {"WWWWWWWWW", "WkkkE.saW", "W.......W", "We.....bW", "Ww.....BW", "Wss.DDDDW", "WWWWWWWWW"},
                    {"WWWWWWWWW", "Wkkk...TW", "W.......W", "WT......W", "W.......W", "W...DDDDW", "WWWWWWWWW"},
                    {"WWWWWWWWW", "W.......W", "W.......W", "W.......W", "W.......W", "W.......W", "WWWWWWWWW"}
            },
            {
                    {"WWWWWWWWW", "WffSSf.tW", "W.......W", "Wr......W", "Wr.....bW", "WCC.DD.BW", "WWWWWWWWW"},
                    {"WWWWWWWWW", "WT.....TW", "W.......W", "Wr......W", "W.......W", "W...DD.TW", "WWWWWWWWW"},
                    {"WWWWWWWWW", "W.......W", "W.......W", "W.......W", "W.......W", "W.......W", "WWWWWWWWW"}
            }
    };

    private static final String[][] WALLS = {
            {"spruce_planks", "oak_planks"},
            {"stone_bricks", "polished_andesite"},
            {"cobblestone", "spruce_planks"}
    };

    private BaseLayout() {
    }

    public static int variants() {
        return PLANS.length;
    }

    /** @param turns 0 bis 3 Vierteldrehungen im Uhrzeigersinn */
    public static Plan plan(int variant, int turns, boolean nether) {
        String[][] levels = PLANS[variant];
        int width = levels[0][0].length();
        int depth = levels[0].length;
        int height = levels.length + 2;
        String wall = nether ? "polished_blackstone_bricks" : WALLS[variant][0];
        String floor = nether ? "nether_bricks" : WALLS[variant][1];

        List<Cell> cells = new ArrayList<>();
        for (int y = 0; y < height; y++) {
            for (int z = 0; z < depth; z++) {
                for (int x = 0; x < width; x++) {
                    String block;
                    if (y == 0) {
                        block = floor;
                    } else if (y == height - 1) {
                        block = wall;
                    } else {
                        block = block(levels[y - 1], x, z, wall, turns);
                    }
                    cells.add(turn(x, y, z, width, depth, turns, block));
                }
            }
        }
        boolean swapped = turns % 2 == 1;
        return new Plan(swapped ? depth : width, height, swapped ? width : depth, cells);
    }

    private static Cell turn(int x, int y, int z, int width, int depth, int turns, String block) {
        for (int i = 0; i < turns; i++) {
            int newX = depth - 1 - z;
            z = x;
            x = newX;
            int swap = width;
            width = depth;
            depth = swap;
        }
        return new Cell(x, y, z, block);
    }

    private static String direction(int direction, int turns) {
        return DIRECTIONS[(direction + turns) % 4];
    }

    /** Richtung weg von der Wand, an der der Block steht (0=Nord, 1=Ost, 2=Süd, 3=West). */
    private static int away(String[] rows, int x, int z) {
        if (z == 1) {
            return 2;
        }
        if (z == rows.length - 2) {
            return 0;
        }
        return x == 1 ? 1 : 3;
    }

    private static String block(String[] rows, int x, int z, String wall, int turns) {
        char symbol = rows[z].charAt(x);
        int away = away(rows, x, z);
        String facing = "[facing=" + direction(away, turns);
        return switch (symbol) {
            case 'W' -> wall;
            case 'C' -> "chest" + facing + ",type=single]";
            case 'D' -> "chest" + facing + ",type=" + half(rows, x, z, away) + "]";
            case 'f' -> "furnace" + facing + "]";
            case 'S' -> "blast_furnace" + facing + "]";
            case 'e' -> "ender_chest" + facing + "]";
            case 'r' -> "barrel" + facing + "]";
            case 's' -> "purple_shulker_box";
            case 'a' -> "anvil" + facing + "]";
            case 'T' -> "wall_torch" + facing + "]";
            case 'b', 'B' -> bed(rows, x, z, symbol, turns);
            case 't' -> "crafting_table";
            case 'E' -> "enchanting_table";
            case 'k' -> "bookshelf";
            case 'w' -> "brewing_stand";
            default -> "air";
        };
    }

    /** Welche Hälfte einer Doppelkiste: der linke Teil hat den Partner im Uhrzeigersinn. */
    private static String half(String[] rows, int x, int z, int away) {
        // Blickrichtung im Uhrzeigersinn: Nord->Ost, Ost->Süd, Süd->West, West->Nord
        int[][] clockwise = {{1, 0}, {0, 1}, {-1, 0}, {0, -1}};
        int dx = clockwise[away][0];
        int dz = clockwise[away][1];
        // Paare werden entlang der Wand von Anfang an gezählt
        int stepX = Math.abs(dx);
        int stepZ = Math.abs(dz);
        int before = 0;
        while (rows[z - stepZ * (before + 1)].charAt(x - stepX * (before + 1)) == 'D') {
            before++;
        }
        boolean firstOfPair = before % 2 == 0;
        boolean partnerAhead = dx > 0 || dz > 0;
        return firstOfPair == partnerAhead ? "left" : "right";
    }

    private static String bed(String[] rows, int x, int z, char part, int turns) {
        char other = part == 'b' ? 'B' : 'b';
        int[][] offsets = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};
        for (int i = 0; i < 4; i++) {
            if (rows[z + offsets[i][1]].charAt(x + offsets[i][0]) == other) {
                int footToHead = part == 'b' ? i : (i + 2) % 4;
                return "red_bed[facing=" + direction(footToHead, turns)
                        + ",part=" + (part == 'b' ? "foot" : "head") + "]";
            }
        }
        return "air";
    }

    /** Trifft der Strahl ab (ox,oy,oz) in Richtung (dx,dy,dz) den Quader? */
    public static boolean rayHitsBox(double ox, double oy, double oz, double dx, double dy, double dz,
                                     double[] min, double[] max) {
        double[] origin = {ox, oy, oz};
        double[] direction = {dx, dy, dz};
        double near = 0;
        double far = Double.MAX_VALUE;
        for (int axis = 0; axis < 3; axis++) {
            if (Math.abs(direction[axis]) < 1e-9) {
                if (origin[axis] < min[axis] || origin[axis] > max[axis]) {
                    return false;
                }
                continue;
            }
            double a = (min[axis] - origin[axis]) / direction[axis];
            double b = (max[axis] - origin[axis]) / direction[axis];
            near = Math.max(near, Math.min(a, b));
            far = Math.min(far, Math.max(a, b));
        }
        return near <= far;
    }
}
