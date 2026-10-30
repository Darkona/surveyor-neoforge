package folk.sisby.surveyor;

import folk.sisby.surveyor.config.SurveyorConfig;
import folk.sisby.surveyor.landmark.Landmark;
import folk.sisby.surveyor.landmark.PoiLandmarks;
import folk.sisby.surveyor.landmark.WorldLandmarks;
import folk.sisby.surveyor.landmark.component.LandmarkComponentTypes;
import folk.sisby.surveyor.structure.WorldStructures;
import folk.sisby.surveyor.terrain.WorldTerrain;
import folk.sisby.surveyor.util.TextUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.portal.PortalShape;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.ChunkWatchEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

public final class SurveyorGameEvents {
	private SurveyorGameEvents() {
	}

	public static void register() {
		NeoForge.EVENT_BUS.addListener(SurveyorGameEvents::onRegisterCommands);
		NeoForge.EVENT_BUS.addListener(SurveyorGameEvents::onPlayerLoggedIn);
		NeoForge.EVENT_BUS.addListener(SurveyorGameEvents::onChunkLoad);
		NeoForge.EVENT_BUS.addListener(SurveyorGameEvents::onChunkUnload);
		NeoForge.EVENT_BUS.addListener(SurveyorGameEvents::onLevelUnload);
		NeoForge.EVENT_BUS.addListener(SurveyorGameEvents::onServerTick);
		NeoForge.EVENT_BUS.addListener(SurveyorGameEvents::onLevelTick);
		NeoForge.EVENT_BUS.addListener(SurveyorGameEvents::onChunkSent);
		NeoForge.EVENT_BUS.addListener(SurveyorGameEvents::onRightClickBlock);
		NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, SurveyorGameEvents::onDeath);
		NeoForge.EVENT_BUS.addListener(SurveyorGameEvents::onClone);
		NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, SurveyorGameEvents::onPortalSpawn);
	}

	private static void onRegisterCommands(RegisterCommandsEvent event) {
		SurveyorCommands.registerCommands(event.getDispatcher(), event.getBuildContext(), event.getCommandSelection());
	}

	private static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
		if (event.getEntity() instanceof ServerPlayer player) ServerSummary.onPlayerJoin(player, player.server);
	}

	private static void onChunkLoad(ChunkEvent.Load event) {
		if (event.getLevel() instanceof ServerLevel world && event.getChunk() instanceof LevelChunk chunk) {
			WorldTerrain.onChunkLoad(world, chunk);
			WorldStructures.onChunkLoad(world, chunk);
			PoiLandmarks.onChunkLoad(world, chunk.getPos());
		}
	}

	private static void onChunkUnload(ChunkEvent.Unload event) {
		if (event.getLevel() instanceof ServerLevel world && event.getChunk() instanceof LevelChunk chunk) WorldTerrain.onChunkUnload(world, chunk);
	}

	private static void onLevelUnload(LevelEvent.Unload event) {
		if (event.getLevel() instanceof ServerLevel world) PoiLandmarks.onLevelUnload(world);
	}

	private static void onServerTick(ServerTickEvent.Post event) {
		ServerSummary.onTick(event.getServer());
		if (SurveyorDebug.on) SurveyorDebug.tick(event.getServer().getTickCount());
	}

	private static void onLevelTick(LevelTickEvent.Post event) {
		if (!(event.getLevel() instanceof ServerLevel world)) return;
		WorldTerrain.onTick(world);
		WorldStructures.onTick(world);
		PoiLandmarks.onTick(world);
		WorldStructures.checkExploration(world);
	}

	private static void onChunkSent(ChunkWatchEvent.Sent event) {
		SurveyorExploration.of(event.getPlayer()).addChunk(event.getLevel().dimension(), event.getPos(), false);
	}

	private static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
		if (!(event.getEntity() instanceof ServerPlayer player) || !player.isShiftKeyDown()) return;
		if (!(event.getItemStack().getItem() instanceof MapItem)) return;
		MapItemSavedData mapState = MapItem.getSavedData(event.getItemStack(), event.getLevel());
		if (mapState == null) return;
		boolean didThing = false;
		BlockState state = event.getLevel().getBlockState(event.getPos());
		if (Surveyor.CONFIG.builtins.recordFromMapItems && state.is(SurveyorMapIntegration.RECORD_FROM_MAP)) {
			SurveyorMapIntegration.recordMapData(player, mapState);
			didThing = true;
		}
		if (!mapState.locked && Surveyor.CONFIG.builtins.recordToMapItems != SurveyorConfig.Builtins.RecordStyle.NONE && state.is(SurveyorMapIntegration.RECORD_TO_MAP)) {
			SurveyorMapIntegration.applyMapData(player, mapState);
			didThing = true;
		}
		if (didThing) {
			player.level().playSound(null, player, SoundEvents.UI_CARTOGRAPHY_TABLE_TAKE_RESULT, player.getSoundSource(), 1.0F, 0.7F);
			event.setCancellationResult(InteractionResult.SUCCESS);
			event.setCanceled(true);
		}
	}

	private static void onDeath(LivingDeathEvent event) {
		if (event.isCanceled() || !Surveyor.CONFIG.builtins.playerDeathWaypoints) return;
		if (!(event.getEntity() instanceof ServerPlayer self)) return;
		WorldLandmarks landmarks = WorldLandmarks.of(self.serverLevel());
		if (landmarks == null) return;
		landmarks.put(Landmark.createIncremental(landmarks, Surveyor.getUuid(self), Surveyor.id("grave"), builder -> builder
			.add(LandmarkComponentTypes.POS, self.blockPosition())
			.add(LandmarkComponentTypes.NAME, TextUtil.stripInteraction(self.getCombatTracker().getDeathMessage()))
			.add(LandmarkComponentTypes.TIME, self.level().getDayTime())
			.add(LandmarkComponentTypes.SEED, self.getRandom().nextInt())
		));
	}

	private static void onClone(PlayerEvent.Clone event) {
		if (event.getEntity() instanceof ServerPlayer player && event.getOriginal() instanceof ServerPlayer original) {
			PlayerSummary.of(player).copyFrom(PlayerSummary.of(original));
		}
	}

	private static void onPortalSpawn(BlockEvent.PortalSpawnEvent event) {
		if (!Surveyor.CONFIG.builtins.netherPortalLandmarks || !(event.getLevel() instanceof ServerLevel world)) return;
		PortalShape shape = event.getPortalSize();
		BlockPos bottomLeft = shape.bottomLeft;
		if (bottomLeft == null) return;
		BlockPos topRight = bottomLeft.relative(Direction.UP, shape.height - 1).relative(shape.rightDir, shape.width - 1);
		world.getServer().tell(new TickTask(world.getServer().getTickCount(), () -> addPortalLandmark(world, bottomLeft, topRight)));
	}

	private static void addPortalLandmark(ServerLevel world, BlockPos bottomLeft, BlockPos topRight) {
		if (!world.getBlockState(bottomLeft).is(Blocks.NETHER_PORTAL)) return;
		WorldLandmarks landmarks = WorldLandmarks.of(world);
		if (landmarks == null) return;
		ResourceLocation id = ResourceLocation.fromNamespaceAndPath(PoiTypes.NETHER_PORTAL.location().getNamespace(), "poi/%s/%s/%s/%s".formatted(PoiTypes.NETHER_PORTAL.location().getPath(), bottomLeft.getX(), bottomLeft.getY(), bottomLeft.getZ()));
		landmarks.put(Landmark.global(id, builder -> LandmarkComponentTypes.forBlock(builder, world, bottomLeft)
			.add(LandmarkComponentTypes.COLOR, DyeColor.PURPLE.getFireworkColor())
			.add(LandmarkComponentTypes.BOX, BoundingBox.fromCorners(bottomLeft, topRight))
		));
	}
}
