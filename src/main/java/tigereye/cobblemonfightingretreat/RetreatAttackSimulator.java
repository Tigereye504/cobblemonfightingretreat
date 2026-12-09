package tigereye.cobblemonfightingretreat;

import com.cobblemon.mod.common.api.moves.Move;
import com.cobblemon.mod.common.api.moves.MoveTemplate;
import com.cobblemon.mod.common.pokemon.status.PersistentStatus;
import com.cobblemon.mod.common.api.types.ElementalType;
import com.cobblemon.mod.common.pokemon.Pokemon;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * A small Gen 9-style damage simulation for the parting attacks.
 *
 * Simplifications: no crits, abilities, held items, weather, or stat stages. Moves with no fixed
 * base power (Seismic Toss, Gyro Ball, OHKO moves, etc.) are not considered damaging moves here.
 */
final class RetreatAttackSimulator {

    enum Outcome { DEFEATED, HURT, EVADED }

    /** A persistent status a move may inflict, and the chance it does. */
    record StatusEffect(PersistentStatus status, double chance) {}

    /** Keyed by move name (lowercase Showdown-style id, e.g. "flamethrower"). */
    private static final Map<String, StatusEffect> STATUS_TABLE = new HashMap<>();

    static {
        // TODO: fill in the move -> persistent status table, e.g.
        //   STATUS_TABLE.put("flamethrower", new StatusEffect(<burn status>, 0.10));
    }

    private record Matchup(Set<String> superEffective, Set<String> resisted, Set<String> immune) {}

    private static final Map<String, Matchup> TYPE_CHART = new HashMap<>();

    static {
        chart("normal",   List.of(), List.of("rock", "steel"), List.of("ghost"));
        chart("fire",     List.of("grass", "ice", "bug", "steel"), List.of("fire", "water", "rock", "dragon"), List.of());
        chart("water",    List.of("fire", "ground", "rock"), List.of("water", "grass", "dragon"), List.of());
        chart("electric", List.of("water", "flying"), List.of("electric", "grass", "dragon"), List.of("ground"));
        chart("grass",    List.of("water", "ground", "rock"),
                List.of("fire", "grass", "poison", "flying", "bug", "dragon", "steel"), List.of());
        chart("ice",      List.of("grass", "ground", "flying", "dragon"), List.of("fire", "water", "ice", "steel"), List.of());
        chart("fighting", List.of("normal", "ice", "rock", "dark", "steel"),
                List.of("poison", "flying", "psychic", "bug", "fairy"), List.of("ghost"));
        chart("poison",   List.of("grass", "fairy"), List.of("poison", "ground", "rock", "ghost"), List.of("steel"));
        chart("ground",   List.of("fire", "electric", "poison", "rock", "steel"), List.of("grass", "bug"), List.of("flying"));
        chart("flying",   List.of("grass", "fighting", "bug"), List.of("electric", "rock", "steel"), List.of());
        chart("psychic",  List.of("fighting", "poison"), List.of("psychic", "steel"), List.of("dark"));
        chart("bug",      List.of("grass", "psychic", "dark"),
                List.of("fire", "fighting", "poison", "flying", "ghost", "steel", "fairy"), List.of());
        chart("rock",     List.of("fire", "ice", "flying", "bug"), List.of("fighting", "ground", "steel"), List.of());
        chart("ghost",    List.of("psychic", "ghost"), List.of("dark"), List.of("normal"));
        chart("dragon",   List.of("dragon"), List.of("steel"), List.of("fairy"));
        chart("dark",     List.of("psychic", "ghost"), List.of("fighting", "dark", "fairy"), List.of());
        chart("steel",    List.of("ice", "rock", "fairy"), List.of("fire", "water", "electric", "steel"), List.of());
        chart("fairy",    List.of("fighting", "dragon", "dark"), List.of("fire", "poison", "steel"), List.of());
    }

    private RetreatAttackSimulator() {}

    private static void chart(String type, List<String> superEffective, List<String> resisted, List<String> immune) {
        TYPE_CHART.put(type, new Matchup(Set.copyOf(superEffective), Set.copyOf(resisted), Set.copyOf(immune)));
    }

    // ---------------------------------------------------------------- move selection

    /** Known moves with PP remaining that deal fixed-power damage. */
    static List<Move> damagingMoves(Pokemon attacker) {
        List<Move> result = new ArrayList<>();
        for (Move move : attacker.getMoveSet().getMoves()) {
            if (move.getCurrentPp() < 1) {
                continue;
            }
            MoveTemplate template = move.getTemplate();
            if ("status".equalsIgnoreCase(template.getDamageCategory().getName())) {
                continue;
            }
            if (template.getPower() <= 0) {
                continue;
            }
            result.add(move);
        }
        return result;
    }

    /** True for moves that hit every defender rather than a single one (e.g. Earthquake, Surf). */
    static boolean isMultiTarget(Move move) {
        String target = move.getTemplate().getTarget().name();
        return target.equalsIgnoreCase("allAdjacent") || target.equalsIgnoreCase("allAdjacentFoes");
    }

    // ---------------------------------------------------------------- resolution

    /**
     * Resolves one attack against one living defender, applying damage (and any status) directly.
     *
     * @param livingTargets number of living defenders this move is hitting, for the spread penalty
     */
    static Outcome resolve(Pokemon attacker, Move move, Pokemon defender, int livingTargets) {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        MoveTemplate template = move.getTemplate();

        // Accuracy. A non-positive value means the move never misses.
        double accuracy = template.getAccuracy();
        if (accuracy > 0 && rng.nextDouble() * 100.0 >= accuracy) {
            return Outcome.EVADED;
        }

        String moveType = template.getElementalType().getName().toLowerCase(Locale.ROOT);
        double effectiveness = effectiveness(moveType, defender);
        if (effectiveness <= 0) {
            return Outcome.EVADED;
        }

        boolean physical = "physical".equalsIgnoreCase(template.getDamageCategory().getName());
        double atk = physical ? attacker.getAttack() : attacker.getSpecialAttack();
        double def = Math.max(1, physical ? defender.getDefence() : defender.getSpecialDefence());

        double base = ((2.0 * attacker.getLevel() / 5.0 + 2.0) * template.getPower() * atk / def) / 50.0 + 2.0;

        double spread = (isMultiTarget(move) && livingTargets > 1) ? 0.75 : 1.0;
        double stab = hasType(attacker, moveType) ? 1.5 : 1.0;
        double roll = 0.85 + rng.nextDouble() * 0.15;

        int damage = Math.max(1, (int) (base * spread * stab * effectiveness * roll));
        int newHealth = Math.max(0, defender.getCurrentHealth() - damage);
        defender.setCurrentHealth(newHealth);

        if (newHealth == 0) {
            return Outcome.DEFEATED;
        }

        // Any non-immune hit deals at least 1 damage, so the outcome is HURT either way;
        // this just applies the status as a side effect.
        tryInflictStatus(move, defender);
        return Outcome.HURT;
    }

    // ---------------------------------------------------------------- helpers

    private static double effectiveness(String moveType, Pokemon defender) {
        Matchup matchup = TYPE_CHART.get(moveType);
        if (matchup == null) {
            return 1.0;
        }
        double multiplier = 1.0;
        for (ElementalType type : defender.getTypes()) {
            String name = type.getName().toLowerCase(Locale.ROOT);
            if (matchup.immune().contains(name)) {
                return 0.0;
            }
            if (matchup.superEffective().contains(name)) {
                multiplier *= 2.0;
            } else if (matchup.resisted().contains(name)) {
                multiplier *= 0.5;
            }
        }
        return multiplier;
    }

    private static boolean hasType(Pokemon pokemon, String typeName) {
        for (ElementalType type : pokemon.getTypes()) {
            if (type.getName().equalsIgnoreCase(typeName)) {
                return true;
            }
        }
        return false;
    }

    /** Rolls and applies a persistent status from the move, if the table has an entry for it. */
    private static boolean tryInflictStatus(Move move, Pokemon defender) {
        if(defender.isFainted()){
            return false;
        }
        StatusEffect effect = STATUS_TABLE.get(move.getName().toLowerCase(Locale.ROOT));
        if (effect == null) {
            return false;
        }
        if (defender.getStatus() != null) {
            return false; // already has a persistent status
        }
        if (isImmuneToStatus(effect.status(), defender)) {
            return false;
        }
        if (ThreadLocalRandom.current().nextDouble() >= effect.chance()) {
            return false;
        }
        defender.applyStatus(effect.status());
        return true;
    }

    private static boolean isImmuneToStatus(PersistentStatus status, Pokemon defender) {
        String id = status.getShowdownName();
        for (ElementalType type : defender.getTypes()) {
            String name = type.getName().toLowerCase(Locale.ROOT);
            switch (id) {
                case "brn" -> { if (name.equals("fire")) return true; }
                case "par" -> { if (name.equals("electric")) return true; }
                case "psn", "tox" -> { if (name.equals("poison") || name.equals("steel")) return true; }
                case "frz" -> { if (name.equals("ice")) return true; }
                default -> { }
            }
        }
        return false;
    }
}