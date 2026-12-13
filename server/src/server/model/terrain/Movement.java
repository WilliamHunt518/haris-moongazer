package server.model.terrain;

/**
 * How an agent gets about. AIR is the classic HARIS behaviour (straight lines at a constant speed); GROUND and WATER
 * plan routes over the scenario's terrain file and change speed with the ground under them.
 */
public enum Movement {
    AIR, GROUND, WATER;

    /** Parses a scenario value ("air", "ground", "land", "water", "sea", "boat"); null or unknown means AIR. */
    public static Movement parse(Object value) {
        if (!(value instanceof String s)) return AIR;
        return switch (s.trim().toLowerCase()) {
            case "ground", "land", "road", "ugv" -> GROUND;
            case "water", "sea", "boat", "usv" -> WATER;
            default -> AIR;
        };
    }
}
