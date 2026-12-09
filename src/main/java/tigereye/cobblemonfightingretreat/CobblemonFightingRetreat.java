package tigereye.cobblemonfightingretreat;

import com.cobblemon.mod.common.api.Priority;
import com.cobblemon.mod.common.api.events.CobblemonEvents;
import com.cobblemon.mod.common.api.events.battles.BattleFledEvent;
import com.cobblemon.mod.common.api.moves.Move;
import com.cobblemon.mod.common.battles.ActiveBattlePokemon;
import com.cobblemon.mod.common.pokemon.Pokemon;
import kotlin.Unit;
import net.fabricmc.api.ModInitializer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * When a player flees a wild Pokemon battle, each active wild Pokemon gets one parting attack:
 *
 *  - It picks a random damaging move it knows that has PP left (no such move = no attack).
 *  - It picks a random active player Pokemon as the target, or every active player Pokemon
 *    if the move is a multi-target move (e.g. Earthquake).
 *  - Moves and targets are all chosen first, then resolved in order. A target that is already
 *    fainted when its attack resolves is skipped.
 *
 * Each resolved hit sends "<Defender> <was defeated by/was hurt by/evaded> <Attacker>'s <Move>
 * while you fled!". If no attacks are made at all, each wild Pokemon sends "<Attacker> lets you flee."
 */
public class CobblemonFightingRetreat implements ModInitializer {

    private static final String RUN_AWAY_ABILITY = "runaway";

    /** An attack chosen during the planning phase, resolved later. */
    private record PlannedAttack(Pokemon attacker, Move move, List<Pokemon> targets) {}

    @Override
    public void onInitialize() {
        CobblemonEvents.BATTLE_FLED.subscribe(Priority.NORMAL, event -> {
            onBattleFled(event);
            return Unit.INSTANCE; // Kotlin handlers return Unit
        });
    }

    private static void onBattleFled(BattleFledEvent event) {
        // Wild battles only.
        if (!event.getBattle().isPvW()) {
            return;
        }

        var actor = event.getPlayer();
        ServerPlayer player = actor.getEntity();
        if (player == null) {
            return;
        }

        // Defenders: the fleeing player's active, non-fainted Pokemon.
        List<Pokemon> defenders = collectLiving(actor.getActivePokemon());
        if (defenders.isEmpty()) {
            return;
        }

        // Run Away: the first active Pokemon with the ability covers the retreat, no attacks.
        for (Pokemon pokemon : defenders) {
            if (RUN_AWAY_ABILITY.equals(pokemon.getAbility().getName())) {
                player.sendSystemMessage(pokemon.getDisplayName(false)
                        .append(Component.literal("'s Run Away let it safely cover your retreat!")));
                return;
            }
        }

        // Attackers: the active, non-fainted opposing Pokemon.
        List<Pokemon> attackers = collectLiving(actor.getSide().getOppositeSide().getActivePokemon());
        if (attackers.isEmpty()) {
            return;
        }

        // Phase 1: plan. Choose every move and target before anything resolves.
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        List<PlannedAttack> plan = new ArrayList<>();
        for (Pokemon attacker : attackers) {
            List<Move> options = RetreatAttackSimulator.damagingMoves(attacker);
            if (options.isEmpty()) {
                continue;
            }
            Move move = options.get(rng.nextInt(options.size()));
            List<Pokemon> targets = RetreatAttackSimulator.isMultiTarget(move)
                    ? new ArrayList<>(defenders)
                    : List.of(defenders.get(rng.nextInt(defenders.size())));
            plan.add(new PlannedAttack(attacker, move, targets));
        }

        if (plan.isEmpty()) {
            for (Pokemon attacker : attackers) {
                player.sendSystemMessage(attacker.getDisplayName(false)
                        .append(Component.literal(" lets you flee.")));
            }
            return;
        }

        // Phase 2: resolve in order.
        for (PlannedAttack attack : plan) {
            int livingTargets = (int) attack.targets().stream()
                    .filter(t -> t.getCurrentHealth() > 0)
                    .count();
            for (Pokemon target : attack.targets()) {
                if (target.getCurrentHealth() <= 0) {
                    continue; // already knocked out, skip
                }
                RetreatAttackSimulator.Outcome outcome =
                        RetreatAttackSimulator.resolve(attack.attacker(), attack.move(), target, livingTargets);
                player.sendSystemMessage(buildMessage(target, outcome, attack.attacker(), attack.move()));
            }
        }
    }

    private static List<Pokemon> collectLiving(List<ActiveBattlePokemon> actives) {
        List<Pokemon> result = new ArrayList<>();
        for (ActiveBattlePokemon active : actives) {
            var battlePokemon = active.getBattlePokemon();
            if (battlePokemon == null) {
                continue;
            }
            Pokemon pokemon = battlePokemon.getEffectedPokemon();
            if (pokemon.getCurrentHealth() > 0) {
                result.add(pokemon);
            }
        }
        return result;
    }

    private static Component buildMessage(Pokemon defender, RetreatAttackSimulator.Outcome outcome,
                                          Pokemon attacker, Move move) {
        String verb = switch (outcome) {
            case DEFEATED -> " was defeated by ";
            case HURT -> " was hurt by ";
            case EVADED -> " evaded ";
        };
        return defender.getDisplayName(false)
                .append(Component.literal(verb))
                .append(attacker.getDisplayName(false))
                .append(Component.literal("'s "))
                .append(move.getDisplayName())
                .append(Component.literal(" while you fled!"));
    }
}