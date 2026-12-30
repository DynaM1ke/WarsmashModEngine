package com.etheller.warsmash.viewer5.handlers.w3x.simulation.ai;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.badlogic.gdx.math.Rectangle;
import com.etheller.warsmash.util.War3ID;
import com.etheller.warsmash.util.WarsmashConstants;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.CDestructable;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.CDestructableEnumFunction;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.CSimulation;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.CUnit;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.CUnitType;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.abilities.CAbility;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.abilities.harvest.CAbilityHarvest;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.abilities.harvest.CAbilityWispHarvest;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.abilities.mine.CAbilityBlightedGoldMine;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.abilities.mine.CAbilityEntangledMine;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.abilities.mine.CAbilityGoldMine;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.abilities.targeting.AbilityPointTarget;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.behaviors.CBehavior;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.orders.OrderIds;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.players.CAllianceType;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.players.CMapControl;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.players.CPlayer;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.players.CRace;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.players.CRaceManagerEntry;
import com.etheller.warsmash.viewer5.handlers.w3x.simulation.trigger.enumtypes.CPlayerSlotState;

/**
 * Stage 1 native deterministic skirmish AI for Warsmash HTML/Desktop.
 *
 * Evaluates at most one computer player per tick (each player once every
 * UPDATE_INTERVAL_TICKS ticks). Uses zero randomness and issues standard unit
 * orders so multiplayer lockstep stays deterministic when all peers run the
 * same build.
 */
public class CSkirmishAI {
	private static final int UPDATE_INTERVAL_TICKS = 20;
	private static final int INITIAL_DELAY_TICKS = 20;
	private static final int MAX_GOLD_WORKERS = 5;
	private static final int UNDEAD_LUMBER_TARGET = 3;
	private static final float DEFENSE_RADIUS_SQ = 1000f * 1000f;
	private static final float TREE_SEARCH_NEAR_RADIUS = 1000f;
	private static final float TREE_SEARCH_FAR_RADIUS = 2500f;
	private static final float MAX_TREE_DISTANCE_SQ = TREE_SEARCH_FAR_RADIUS * TREE_SEARCH_FAR_RADIUS;
	private static final int BUILD_FAILURE_COOLDOWN_TICKS = 100;
	private static final int DEFENSE_ORDER_COOLDOWN_TICKS = 40;
	private static final int ATTACK_ORDER_COOLDOWN_TICKS = 60;
	private static final float[] BUILD_RADII = { 320f, 480f, 640f, 800f, 960f };
	private static final int BUILD_ANGLES = 12;

	private static final RaceProfile HUMAN_PROFILE = new RaceProfile(
			new War3ID[] { War3ID.fromString("htow"), War3ID.fromString("hkee"), War3ID.fromString("hcas") },
			War3ID.fromString("hpea"), War3ID.fromString("hhou"), War3ID.fromString("hbar"),
			War3ID.fromString("halt"), War3ID.fromString("hfoo"), War3ID.fromString("Hamg"),
			null, false, false);
	private static final RaceProfile ORC_PROFILE = new RaceProfile(
			new War3ID[] { War3ID.fromString("ogre"), War3ID.fromString("ostr"), War3ID.fromString("ofrt") },
			War3ID.fromString("opeo"), War3ID.fromString("otrb"), War3ID.fromString("obar"),
			War3ID.fromString("oalt"), War3ID.fromString("ogru"), War3ID.fromString("Obla"),
			null, false, false);
	private static final RaceProfile UNDEAD_PROFILE = new RaceProfile(
			new War3ID[] { War3ID.fromString("unpl"), War3ID.fromString("unp1"), War3ID.fromString("unp2") },
			War3ID.fromString("uaco"), War3ID.fromString("uzig"), War3ID.fromString("usep"),
			War3ID.fromString("uaod"), War3ID.fromString("ugho"), War3ID.fromString("Udea"),
			War3ID.fromString("ugol"), true, false);
	private static final RaceProfile NIGHTELF_PROFILE = new RaceProfile(
			new War3ID[] { War3ID.fromString("etol"), War3ID.fromString("etoa"), War3ID.fromString("etoe") },
			War3ID.fromString("ewsp"), War3ID.fromString("emow"), War3ID.fromString("eaom"),
			War3ID.fromString("eate"), War3ID.fromString("earc"), War3ID.fromString("Edem"),
			War3ID.fromString("egol"), false, true);

	@SuppressWarnings("unchecked")
	private final Set<Integer>[] goldWorkersByPlayer = new Set[WarsmashConstants.MAX_PLAYERS];
	private final int[] buildCooldownUntilTick = new int[WarsmashConstants.MAX_PLAYERS];
	private final int[] lastDefenseOrderTick = new int[WarsmashConstants.MAX_PLAYERS];
	private final int[] lastAttackOrderTick = new int[WarsmashConstants.MAX_PLAYERS];

	// Reusable per-turn scratch buffers to avoid allocations in the TeaVM worker
	private final List<CUnit> townHalls = new ArrayList<>();
	private final List<CUnit> workers = new ArrayList<>();
	private final List<CUnit> idleWorkers = new ArrayList<>();
	private final List<CUnit> barracks = new ArrayList<>();
	private final List<CUnit> altars = new ArrayList<>();
	private final List<CUnit> idleCombat = new ArrayList<>();
	private final List<CUnit> undeadLumberGhouls = new ArrayList<>();
	private final Set<Integer> livingWorkerIds = new HashSet<>();
	private final Rectangle treeSearchRect = new Rectangle();
	private final NearestTreeFinder nearestTreeFinder = new NearestTreeFinder();

	public CSkirmishAI() {
		for (int i = 0; i < this.goldWorkersByPlayer.length; i++) {
			this.goldWorkersByPlayer[i] = new HashSet<>();
		}
	}

	public void update(final CSimulation simulation) {
		final int tick = simulation.getGameTurnTick();
		if (tick < INITIAL_DELAY_TICKS) {
			return;
		}
		final int maxActivePlayers = WarsmashConstants.MAX_PLAYERS - 4;
		final int playerIndex = tick % UPDATE_INTERVAL_TICKS;
		if (playerIndex >= maxActivePlayers) {
			return;
		}
		final CPlayer player = simulation.getPlayer(playerIndex);
		if ((player.getController() != CMapControl.COMPUTER)
				|| (player.getSlotState() != CPlayerSlotState.PLAYING)) {
			return;
		}
		final RaceProfile profile = resolveProfile(player.getRace());
		if (profile == null) {
			return;
		}
		runPlayerTurn(simulation, playerIndex, player, profile);
	}

	private RaceProfile resolveProfile(final CRace race) {
		if (race == null) {
			return HUMAN_PROFILE;
		}
		final CRaceManagerEntry entry = WarsmashConstants.RACE_MANAGER != null
				? WarsmashConstants.RACE_MANAGER.get(race)
				: null;
		if (entry != null && entry.getKey() != null) {
			final String key = entry.getKey().toUpperCase();
			if (key.contains("ORC")) {
				return ORC_PROFILE;
			}
			if (key.contains("UNDEAD")) {
				return UNDEAD_PROFILE;
			}
			if (key.contains("NIGHTELF") || key.contains("ELF")) {
				return NIGHTELF_PROFILE;
			}
			if (key.contains("HUMAN")) {
				return HUMAN_PROFILE;
			}
		}
		switch (race.getId()) {
		case 2:
			return ORC_PROFILE;
		case 3:
			return UNDEAD_PROFILE;
		case 4:
			return NIGHTELF_PROFILE;
		case 1:
		default:
			return HUMAN_PROFILE;
		}
	}

	private void runPlayerTurn(final CSimulation simulation, final int playerIndex, final CPlayer player,
			final RaceProfile profile) {
		final float[] startLoc = player.getStartLocation();
		final float startX = (startLoc != null && startLoc.length >= 2) ? startLoc[0] : 0f;
		final float startY = (startLoc != null && startLoc.length >= 2) ? startLoc[1] : 0f;

		final AIDifficulty difficulty = player.getAIDifficulty() != null
				? player.getAIDifficulty()
				: AIDifficulty.NORMAL;
		final int targetWorkers;
		final int waveSize;
		switch (difficulty) {
		case NEWBIE:
			targetWorkers = profile.undead ? 5 : 5;
			waveSize = 4;
			break;
		case INSANE:
			targetWorkers = profile.undead ? 5 : 9;
			waveSize = 8;
			break;
		case NORMAL:
		default:
			targetWorkers = profile.undead ? 5 : 7;
			waveSize = 6;
			break;
		}

		final int tick = simulation.getGameTurnTick();
		final List<CUnit> townHalls = this.townHalls;
		final List<CUnit> workers = this.workers;
		final List<CUnit> idleWorkers = this.idleWorkers;
		final List<CUnit> barracks = this.barracks;
		final List<CUnit> altars = this.altars;
		final List<CUnit> idleCombat = this.idleCombat;
		final List<CUnit> undeadLumberGhouls = this.undeadLumberGhouls;
		final Set<Integer> livingWorkerIds = this.livingWorkerIds;
		townHalls.clear();
		workers.clear();
		idleWorkers.clear();
		barracks.clear();
		altars.clear();
		idleCombat.clear();
		undeadLumberGhouls.clear();
		livingWorkerIds.clear();

		int supplyConstructing = 0;
		int barracksCount = 0;
		int barracksConstructing = 0;
		int altarCount = 0;
		int altarConstructing = 0;
		int heroCount = 0;

		CUnit bestGoldMine = null;
		float bestGoldMineDistSq = Float.MAX_VALUE;
		CUnit bestPreferredMine = null;
		float bestPreferredMineDistSq = Float.MAX_VALUE;

		CUnit nearestThreat = null;
		float nearestThreatDistSq = DEFENSE_RADIUS_SQ;
		CUnit nearestEnemyBuilding = null;
		float nearestEnemyBuildingDistSq = Float.MAX_VALUE;
		CUnit nearestEnemyUnit = null;
		float nearestEnemyUnitDistSq = Float.MAX_VALUE;

		final int maxActivePlayers = WarsmashConstants.MAX_PLAYERS - 4;
		final List<CUnit> units = simulation.getUnits();
		for (int i = 0; i < units.size(); i++) {
			final CUnit u = units.get(i);
			if (u.isDead()) {
				continue;
			}
			final int owner = u.getPlayerIndex();
			final War3ID typeId = u.getUnitType().getTypeId();

			if (owner == playerIndex) {
				if (profile.isTownHall(typeId)) {
					if (!u.isConstructing()) {
						townHalls.add(u);
					}
				}
				else if (typeId.equals(profile.workerId)) {
					workers.add(u);
					livingWorkerIds.add(u.getHandleId());
					if (isIdle(u)) {
						idleWorkers.add(u);
					}
				}
				else if (typeId.equals(profile.supplyId)) {
					if (u.isConstructing()) {
						supplyConstructing++;
					}
				}
				else if (typeId.equals(profile.barracksId)) {
					barracksCount++;
					if (u.isConstructing()) {
						barracksConstructing++;
					}
					else {
						barracks.add(u);
					}
				}
				else if (typeId.equals(profile.altarId)) {
					altarCount++;
					if (u.isConstructing()) {
						altarConstructing++;
					}
					else {
						altars.add(u);
					}
				}
				else if (u.isHero()) {
					heroCount++;
					if (isIdle(u)) {
						idleCombat.add(u);
					}
				}
				else if (!u.isBuilding()) {
					if (profile.undead && typeId.equals(profile.combatUnitId)
							&& (undeadLumberGhouls.size() < UNDEAD_LUMBER_TARGET)) {
						undeadLumberGhouls.add(u);
					}
					else if (isIdle(u)) {
						idleCombat.add(u);
					}
				}
				continue;
			}

			// Gold mines (neutral or owned haunted/entangled)
			final float dSq = distSq(u.getX(), u.getY(), startX, startY);
			if (isPreferredMine(u, owner, playerIndex, profile)) {
				if (dSq < bestPreferredMineDistSq) {
					bestPreferredMineDistSq = dSq;
					bestPreferredMine = u;
				}
			}
			else if (isStandardGoldMine(u)) {
				if (dSq < bestGoldMineDistSq) {
					bestGoldMineDistSq = dSq;
					bestGoldMine = u;
				}
			}

			// Hostile enemy detection (skip passive neutral players)
			if ((owner < maxActivePlayers) && !player.hasAlliance(owner, CAllianceType.PASSIVE)) {
				if (dSq < nearestThreatDistSq) {
					nearestThreatDistSq = dSq;
					nearestThreat = u;
				}
				if (u.isBuilding()) {
					if (dSq < nearestEnemyBuildingDistSq) {
						nearestEnemyBuildingDistSq = dSq;
						nearestEnemyBuilding = u;
					}
				}
				else if (dSq < nearestEnemyUnitDistSq) {
					nearestEnemyUnitDistSq = dSq;
					nearestEnemyUnit = u;
				}
			}
		}

		final float anchorX = townHalls.isEmpty() ? startX : townHalls.get(0).getX();
		final float anchorY = townHalls.isEmpty() ? startY : townHalls.get(0).getY();

		// 1. Prune dead gold workers and assign idle workers to gold / lumber
		final Set<Integer> goldWorkers = this.goldWorkersByPlayer[playerIndex];
		goldWorkers.retainAll(livingWorkerIds);
		final CUnit mineTarget = bestPreferredMine != null ? bestPreferredMine : bestGoldMine;

		for (int i = 0; i < idleWorkers.size(); i++) {
			final CUnit worker = idleWorkers.get(i);
			final boolean needsGold = (mineTarget != null)
					&& (goldWorkers.contains(worker.getHandleId()) || (goldWorkers.size() < MAX_GOLD_WORKERS));
			if (needsGold && orderHarvestMine(simulation, worker, mineTarget)) {
				goldWorkers.add(worker.getHandleId());
			}
			else if (!profile.undead) {
				goldWorkers.remove(worker.getHandleId());
				orderHarvestTree(simulation, worker, anchorX, anchorY);
			}
		}

		if (profile.undead) {
			for (int i = 0; i < undeadLumberGhouls.size(); i++) {
				final CUnit ghoul = undeadLumberGhouls.get(i);
				if (isIdle(ghoul)) {
					orderHarvestTree(simulation, ghoul, anchorX, anchorY);
				}
			}
		}

		// 2. Train workers from idle town halls
		if (!townHalls.isEmpty() && (workers.size() < targetWorkers)) {
			final CUnit hall = townHalls.get(0);
			if (!hall.isBuildQueueActive()) {
				hall.order(simulation, profile.workerId.getValue(), null);
			}
		}

		// 3. Base construction (use an idle worker first, else any non-primary-gold worker)
		final CUnit builder = pickBuilder(idleWorkers, workers, goldWorkers);
		if ((builder != null) && (tick >= this.buildCooldownUntilTick[playerIndex])) {
			final int foodUsed = player.getFoodUsed();
			final int foodCap = player.getFoodCap();
			if ((foodUsed + 3 >= foodCap) && (foodCap < 100) && (supplyConstructing == 0)) {
				tryBuildNear(simulation, playerIndex, player, tick, builder, profile.supplyId, anchorX, anchorY);
			}
			else if ((barracksCount == 0) && (barracksConstructing == 0)) {
				tryBuildNear(simulation, playerIndex, player, tick, builder, profile.barracksId, anchorX, anchorY);
			}
			else if ((barracksCount >= 1) && (altarCount == 0) && (altarConstructing == 0)) {
				tryBuildNear(simulation, playerIndex, player, tick, builder, profile.altarId, anchorX, anchorY);
			}
			else if ((difficulty != AIDifficulty.NEWBIE) && (barracksCount < 2)
					&& (player.getGold() >= 500) && (barracksConstructing == 0)) {
				tryBuildNear(simulation, playerIndex, player, tick, builder, profile.barracksId, anchorX, anchorY);
			}
		}

		// 4. Train Hero from completed Altar
		if (!altars.isEmpty() && (heroCount == 0)) {
			final CUnit altar = altars.get(0);
			if (!altar.isBuildQueueActive()) {
				altar.order(simulation, profile.heroId.getValue(), null);
			}
		}

		// 5. Train combat units from completed Barracks
		if (player.getFoodUsed() < player.getFoodCap()) {
			for (int i = 0; i < barracks.size(); i++) {
				final CUnit bar = barracks.get(i);
				if (!bar.isBuildQueueActive()) {
					bar.order(simulation, profile.combatUnitId.getValue(), null);
				}
			}
		}

		// 6. Defense & Attack Waves
		if (nearestThreat != null) {
			if (!idleCombat.isEmpty()
					&& ((tick - this.lastDefenseOrderTick[playerIndex]) >= DEFENSE_ORDER_COOLDOWN_TICKS)) {
				this.lastDefenseOrderTick[playerIndex] = tick;
				final AbilityPointTarget threatPoint = new AbilityPointTarget(nearestThreat.getX(),
						nearestThreat.getY());
				for (int i = 0; i < idleCombat.size(); i++) {
					idleCombat.get(i).order(simulation, OrderIds.attack, threatPoint);
				}
			}
		}
		else if ((idleCombat.size() >= waveSize)
				&& ((tick - this.lastAttackOrderTick[playerIndex]) >= ATTACK_ORDER_COOLDOWN_TICKS)) {
			AbilityPointTarget attackTarget = null;
			if (nearestEnemyBuilding != null) {
				attackTarget = new AbilityPointTarget(nearestEnemyBuilding.getX(), nearestEnemyBuilding.getY());
			}
			else if (nearestEnemyUnit != null) {
				attackTarget = new AbilityPointTarget(nearestEnemyUnit.getX(), nearestEnemyUnit.getY());
			}
			else {
				attackTarget = findEnemyStartLocation(simulation, playerIndex, player, anchorX, anchorY);
			}
			if (attackTarget != null) {
				this.lastAttackOrderTick[playerIndex] = tick;
				for (int i = 0; i < idleCombat.size(); i++) {
					idleCombat.get(i).order(simulation, OrderIds.attack, attackTarget);
				}
			}
		}
	}

	private static boolean isIdle(final CUnit unit) {
		final CBehavior current = unit.getCurrentBehavior();
		return (current == null) || (current == unit.getStopBehavior());
	}

	private static boolean isStandardGoldMine(final CUnit unit) {
		for (final CAbility ability : unit.getAbilities()) {
			if (ability instanceof CAbilityGoldMine) {
				return ((CAbilityGoldMine) ability).getGold() > 0;
			}
		}
		return false;
	}

	private static boolean isPreferredMine(final CUnit unit, final int owner, final int playerIndex,
			final RaceProfile profile) {
		if (profile.preferredMineId == null) {
			return false;
		}
		if (owner != playerIndex) {
			return false;
		}
		if (!unit.getUnitType().getTypeId().equals(profile.preferredMineId)) {
			return false;
		}
		for (final CAbility ability : unit.getAbilities()) {
			if (ability instanceof CAbilityBlightedGoldMine) {
				final CAbilityBlightedGoldMine mine = (CAbilityBlightedGoldMine) ability;
				return (mine.getParentGoldMineAbility() != null) && (mine.getParentGoldMineAbility().getGold() > 0);
			}
			if (ability instanceof CAbilityEntangledMine) {
				final CAbilityEntangledMine mine = (CAbilityEntangledMine) ability;
				return (mine.getParentGoldMineAbility() != null) && (mine.getParentGoldMineAbility().getGold() > 0);
			}
		}
		return false;
	}

	private static boolean orderHarvestMine(final CSimulation simulation, final CUnit worker, final CUnit mine) {
		if (worker.order(simulation, OrderIds.harvest, mine)) {
			return true;
		}
		if (worker.order(simulation, OrderIds.acolyteharvest, mine)) {
			return true;
		}
		return worker.order(simulation, OrderIds.smart, mine);
	}

	private void orderHarvestTree(final CSimulation simulation, final CUnit worker, final float anchorX,
			final float anchorY) {
		final CAbilityHarvest abilityHarvest = worker.getFirstAbilityOfType(CAbilityHarvest.class);
		if (abilityHarvest != null) {
			final CDestructable tree = findNearestTreeInRange(simulation, worker, false);
			if ((tree != null) && (distSq(tree.getX(), tree.getY(), anchorX, anchorY) <= MAX_TREE_DISTANCE_SQ)) {
				if (!worker.order(simulation, OrderIds.harvest, tree)) {
					worker.order(simulation, OrderIds.smart, tree);
				}
			}
			return;
		}
		final CAbilityWispHarvest wispHarvest = worker.getFirstAbilityOfType(CAbilityWispHarvest.class);
		if (wispHarvest != null) {
			final CDestructable nearestTree = findNearestTreeInRange(simulation, worker, true);
			if (nearestTree != null) {
				if (!worker.order(simulation, OrderIds.wispharvest, nearestTree)) {
					worker.order(simulation, OrderIds.smart, nearestTree);
				}
			}
		}
	}

	private CDestructable findNearestTreeInRange(final CSimulation simulation, final CUnit worker,
			final boolean isWisp) {
		final CAbilityHarvest abilityHarvest = isWisp ? null : worker.getFirstAbilityOfType(CAbilityHarvest.class);
		final float wx = worker.getX();
		final float wy = worker.getY();
		CDestructable found = queryNearestTreeRect(simulation, worker, abilityHarvest, isWisp, wx, wy,
				TREE_SEARCH_NEAR_RADIUS);
		if (found != null) {
			return found;
		}
		return queryNearestTreeRect(simulation, worker, abilityHarvest, isWisp, wx, wy, TREE_SEARCH_FAR_RADIUS);
	}

	private CDestructable queryNearestTreeRect(final CSimulation simulation, final CUnit worker,
			final CAbilityHarvest abilityHarvest, final boolean isWisp, final float wx, final float wy,
			final float radius) {
		this.treeSearchRect.set(wx - radius, wy - radius, radius * 2f, radius * 2f);
		this.nearestTreeFinder.reset(simulation, worker, abilityHarvest, isWisp, wx, wy, radius * radius);
		simulation.getWorldCollision().enumDestructablesInRect(this.treeSearchRect, this.nearestTreeFinder);
		return this.nearestTreeFinder.nearest;
	}

	private static final class NearestTreeFinder implements CDestructableEnumFunction {
		private CSimulation simulation;
		private CUnit worker;
		private CAbilityHarvest abilityHarvest;
		private boolean isWisp;
		private float wx;
		private float wy;
		private float bestDistSq;
		private CDestructable nearest;

		void reset(final CSimulation simulation, final CUnit worker, final CAbilityHarvest abilityHarvest,
				final boolean isWisp, final float wx, final float wy, final float maxDistSq) {
			this.simulation = simulation;
			this.worker = worker;
			this.abilityHarvest = abilityHarvest;
			this.isWisp = isWisp;
			this.wx = wx;
			this.wy = wy;
			this.bestDistSq = maxDistSq;
			this.nearest = null;
		}

		@Override
		public boolean call(final CDestructable d) {
			if (d.isDead()) {
				return false;
			}
			if (this.isWisp) {
				if (this.simulation.isTreeOwned(d)
						|| !d.canBeTargetedBy(this.simulation, this.worker, CAbilityWispHarvest.TREE_ALIVE_TYPE_ONLY)) {
					return false;
				}
			}
			else if (!d.canBeTargetedBy(this.simulation, this.worker,
					this.abilityHarvest.getTreeAttack().getTargetsAllowed())) {
				return false;
			}
			final float dSq = distSq(d.getX(), d.getY(), this.wx, this.wy);
			if (dSq < this.bestDistSq) {
				this.bestDistSq = dSq;
				this.nearest = d;
			}
			return false;
		}
	}

	private static CUnit pickBuilder(final List<CUnit> idleWorkers, final List<CUnit> workers,
			final Set<Integer> goldWorkers) {
		if (!idleWorkers.isEmpty()) {
			return idleWorkers.get(0);
		}
		for (int i = 0; i < workers.size(); i++) {
			final CUnit w = workers.get(i);
			if (!goldWorkers.contains(w.getHandleId())) {
				return w;
			}
		}
		return workers.isEmpty() ? null : workers.get(0);
	}

	private boolean tryBuildNear(final CSimulation simulation, final int playerIndex, final CPlayer player,
			final int tick, final CUnit worker, final War3ID buildingId, final float anchorX, final float anchorY) {
		final CUnitType buildingType = simulation.getUnitData().getUnitType(buildingId);
		if ((buildingType == null) || (player.getGold() < buildingType.getGoldCost())
				|| (player.getLumber() < buildingType.getLumberCost())) {
			return false;
		}
		final int orderId = buildingId.getValue();
		for (int r = 0; r < BUILD_RADII.length; r++) {
			final float radius = BUILD_RADII[r];
			for (int a = 0; a < BUILD_ANGLES; a++) {
				final double angle = (2.0 * Math.PI * a) / BUILD_ANGLES;
				final float x = anchorX + (float) (Math.cos(angle) * radius);
				final float y = anchorY + (float) (Math.sin(angle) * radius);
				if (worker.order(simulation, orderId, new AbilityPointTarget(x, y))) {
					return true;
				}
			}
		}
		this.buildCooldownUntilTick[playerIndex] = tick + BUILD_FAILURE_COOLDOWN_TICKS;
		return false;
	}

	private static AbilityPointTarget findEnemyStartLocation(final CSimulation simulation, final int playerIndex,
			final CPlayer player, final float anchorX, final float anchorY) {
		final int maxActivePlayers = WarsmashConstants.MAX_PLAYERS - 4;
		float bestDistSq = Float.MAX_VALUE;
		AbilityPointTarget best = null;
		for (int i = 0; i < maxActivePlayers; i++) {
			if (i == playerIndex) {
				continue;
			}
			final CPlayer other = simulation.getPlayer(i);
			if ((other.getSlotState() != CPlayerSlotState.PLAYING)
					|| (other.getController() == CMapControl.NONE)
					|| player.hasAlliance(i, CAllianceType.PASSIVE)) {
				continue;
			}
			final float[] loc = other.getStartLocation();
			if ((loc != null) && (loc.length >= 2)) {
				final float dSq = distSq(loc[0], loc[1], anchorX, anchorY);
				if (dSq < bestDistSq) {
					bestDistSq = dSq;
					best = new AbilityPointTarget(loc[0], loc[1]);
				}
			}
		}
		return best;
	}

	private static float distSq(final float ax, final float ay, final float bx, final float by) {
		final float dx = ax - bx;
		final float dy = ay - by;
		return (dx * dx) + (dy * dy);
	}

	private static final class RaceProfile {
		final War3ID[] townHallIds;
		final War3ID workerId;
		final War3ID supplyId;
		final War3ID barracksId;
		final War3ID altarId;
		final War3ID combatUnitId;
		final War3ID heroId;
		final War3ID preferredMineId;
		final boolean undead;
		final boolean nightElf;

		RaceProfile(final War3ID[] townHallIds, final War3ID workerId, final War3ID supplyId,
				final War3ID barracksId, final War3ID altarId, final War3ID combatUnitId, final War3ID heroId,
				final War3ID preferredMineId, final boolean undead, final boolean nightElf) {
			this.townHallIds = townHallIds;
			this.workerId = workerId;
			this.supplyId = supplyId;
			this.barracksId = barracksId;
			this.altarId = altarId;
			this.combatUnitId = combatUnitId;
			this.heroId = heroId;
			this.preferredMineId = preferredMineId;
			this.undead = undead;
			this.nightElf = nightElf;
		}

		boolean isTownHall(final War3ID typeId) {
			for (int i = 0; i < this.townHallIds.length; i++) {
				if (this.townHallIds[i].equals(typeId)) {
					return true;
				}
			}
			return false;
		}
	}
}
