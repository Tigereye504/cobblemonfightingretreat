package tigereye.cobblemonretreatpenalty;

import com.cobblemon.mod.common.api.Priority;
import com.cobblemon.mod.common.api.events.CobblemonEvents;
import com.cobblemon.mod.common.api.events.battles.BattleFledEvent;
import com.cobblemon.mod.common.battles.ActiveBattlePokemon;
import com.cobblemon.mod.common.pokemon.Pokemon;
import kotlin.Unit;
import net.fabricmc.api.ModInitializer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.chat.Component;

import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * When a player flees a wild Pokemon battle, their active Pokemon takes damage:
 *
 *   damage = maxHp * (sum of opposing active levels) / (sum of player's active levels)
 *
 * If the damage would bring a Pokemon to 0 HP or below, it faints instead.
 * Already-fainted Pokemon are ignored. If nothing is penalized, no message is sent.
 */
public class CobblemonRetreatPenalty implements ModInitializer {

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

        // The fleeing player's active, non-fainted Pokemon.
        List<Pokemon> targets = new ArrayList<>();
        for (ActiveBattlePokemon active : actor.getActivePokemon()) {
            var battlePokemon = active.getBattlePokemon();
            if (battlePokemon == null) {
                continue;
            }
            Pokemon pokemon = battlePokemon.getEffectedPokemon();
            if (pokemon.getCurrentHealth() > 0) {
                targets.add(pokemon);
            }
        }
        if (targets.isEmpty()) {
            return; // no active Pokemon, or all already fainted
        }

        // Sum of levels of the player's penalized Pokemon.
        long playerLevels = 0;
        for (Pokemon pokemon : targets) {
            playerLevels += pokemon.getLevel();
        }

        // Sum of levels of all active opposing Pokemon.
        long opponentLevels = 0;
        for (ActiveBattlePokemon active : actor.getSide().getOppositeSide().getActivePokemon()) {
            var battlePokemon = active.getBattlePokemon();
            if (battlePokemon != null) {
                opponentLevels += battlePokemon.getEffectedPokemon().getLevel();
            }
        }
        if (playerLevels <= 0 || opponentLevels <= 0) {
            return;
        }

        // Apply the penalty to every target.
        boolean anyKnockedOut = false;
        for (Pokemon pokemon : targets) {
            long damage = (long) pokemon.getMaxHealth() * opponentLevels / playerLevels;
            long currentHealth = pokemon.getCurrentHealth();

            if (damage >= currentHealth) {
                pokemon.setCurrentHealth(0);
                anyKnockedOut = true;
            } else {
                pokemon.setCurrentHealth((int) (currentHealth - damage));
            }
        }

        String outcome = anyKnockedOut ? "knocked out" : "injured";
        Component message;
        if (targets.size() == 1) {
            message = targets.getFirst().getDisplayName(false)
                    .append(Component.literal(" was " + outcome + " covering your retreat!"));
        } else {
            message = Component.literal("Your pokemon were " + outcome + " covering your retreat!");
        }
        player.sendSystemMessage(message);
    }
}