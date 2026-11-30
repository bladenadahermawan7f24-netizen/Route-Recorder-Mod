package com.fezz.routerecorder.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.render.RenderLayers;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

public class RouteRecorderClient implements ClientModInitializer {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Path ROUTE_DIR = FabricLoader.getInstance().getConfigDir().resolve("routerecorder");
	private static final Path SETTINGS_FILE = ROUTE_DIR.resolve("settings.json");
	private static final double MIN_STEP_DISTANCE = 0.75;
	private static final float DEFAULT_BEACON_HEIGHT = 12.0f;
	private static final int MAX_PARTICLES_PER_UPDATE = 12;

	private static RouteSettings routeSettings = new RouteSettings();
	private static boolean isRecording = false;
	private static RouteData activeRoute = new RouteData("unsaved");
	private static final List<RouteData> displayedRoutes = new ArrayList<>();
	private static Vec3d lastRecordedPos = null;
	private static int particleTickCounter = 0;
	private static KeyBinding startRecordingKey;
	private static KeyBinding stopRecordingKey;
	private static KeyBinding openSettingsKey;

	@Override
	public void onInitializeClient() {
		try {
			Files.createDirectories(ROUTE_DIR);
		} catch (IOException e) {
			e.printStackTrace();
		}
		loadSettings();
		KeyBinding.Category controlsCategory = KeyBinding.Category.create(Identifier.of("routerecorder", "controls"));
		startRecordingKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
				"key.routerecorder.start", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, controlsCategory));
		stopRecordingKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
				"key.routerecorder.stop", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, controlsCategory));
		openSettingsKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
				"key.routerecorder.settings", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, controlsCategory));

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (startRecordingKey.wasPressed()) {
				if (client.player != null && client.currentScreen == null) startRecording(client);
			}
			while (stopRecordingKey.wasPressed()) {
				if (client.player != null && client.currentScreen == null) stopRecording();
			}
			while (openSettingsKey.wasPressed()) {
				if (client.player != null && client.currentScreen == null) {
					client.setScreen(new RouteSettingsScreen(client.currentScreen));
				}
			}
			if (client.player == null) return;
			if (routeSettings.particlesEnabled && ++particleTickCounter % routeSettings.particleIntervalTicks == 0) {
				spawnRouteParticles(client);
			}

			if (isRecording) {
				Vec3d currentPos = client.player.getEntityPos();
				if (lastRecordedPos == null || currentPos.distanceTo(lastRecordedPos) >= MIN_STEP_DISTANCE) {
					activeRoute.points.add(new double[]{currentPos.x, currentPos.y, currentPos.z});
					lastRecordedPos = currentPos;
				}
				client.player.sendMessage(Text.literal("§a● [REC] §fTitik terekam: §e" + activeRoute.points.size()), true);
			}
		});

		WorldRenderEvents.AFTER_ENTITIES.register(this::renderRouteLines);

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			dispatcher.register(ClientCommandManager.literal("routerec")
					.executes(ctx -> {
						startRecording(MinecraftClient.getInstance());
						return 1;
					}));
			dispatcher.register(ClientCommandManager.literal("routestop")
					.executes(ctx -> {
						stopRecording();
						return 1;
					}));
			dispatcher.register(ClientCommandManager.literal("routesettings")
					.executes(ctx -> {
						MinecraftClient client = MinecraftClient.getInstance();
						client.setScreen(new RouteSettingsScreen(client.currentScreen));
						return 1;
					}));
			dispatcher.register(ClientCommandManager.literal("route")
					.then(ClientCommandManager.literal("rec")
							.executes(ctx -> {
								startRecording(MinecraftClient.getInstance());
								return 1;
							}))
				.then(ClientCommandManager.literal("stop")
					.executes(ctx -> {
						stopRecording();
						return 1;
					}))
				.then(ClientCommandManager.literal("settings")
					.executes(ctx -> {
						MinecraftClient client = MinecraftClient.getInstance();
						client.setScreen(new RouteSettingsScreen(client.currentScreen));
						return 1;
					}))
					.then(ClientCommandManager.literal("clear")
							.executes(ctx -> {
								clearDisplayedRoutes();
								return 1;
							})
							.then(ClientCommandManager.argument("nama", StringArgumentType.word())
									.executes(ctx -> {
										String name = StringArgumentType.getString(ctx, "nama");
										clearDisplayedRoute(name);
										return 1;
									})))
					.then(ClientCommandManager.literal("save")
							.then(ClientCommandManager.argument("nama", StringArgumentType.word())
									.executes(ctx -> {
										String name = StringArgumentType.getString(ctx, "nama");
										saveRoute(name);
										return 1;
									})))
					.then(ClientCommandManager.literal("load")
							.then(ClientCommandManager.argument("nama", StringArgumentType.word())
									.executes(ctx -> {
										String name = StringArgumentType.getString(ctx, "nama");
										loadRoute(name);
										return 1;
									})))
					.then(ClientCommandManager.literal("loadall")
							.executes(ctx -> {
								loadAllRoutes();
								return 1;
							}))
					.then(ClientCommandManager.literal("delete")
							.then(ClientCommandManager.argument("nama", StringArgumentType.word())
									.executes(ctx -> {
										String name = StringArgumentType.getString(ctx, "nama");
										deleteRoute(name);
										return 1;
									})))
					.then(ClientCommandManager.literal("list")
							.executes(ctx -> {
								listRoutes();
								return 1;
							}))
					.then(ClientCommandManager.literal("color")
							.then(ClientCommandManager.argument("r", IntegerArgumentType.integer(0, 255))
									.then(ClientCommandManager.argument("g", IntegerArgumentType.integer(0, 255))
											.then(ClientCommandManager.argument("b", IntegerArgumentType.integer(0, 255))
													.executes(ctx -> {
										setDisplayedRouteColor(
											IntegerArgumentType.getInteger(ctx, "r"),
											IntegerArgumentType.getInteger(ctx, "g"),
											IntegerArgumentType.getInteger(ctx, "b"));
														return 1;
									})))))
					.then(ClientCommandManager.literal("colorroute")
						.then(ClientCommandManager.argument("nama", StringArgumentType.word())
							.then(ClientCommandManager.argument("r", IntegerArgumentType.integer(0, 255))
								.then(ClientCommandManager.argument("g", IntegerArgumentType.integer(0, 255))
									.then(ClientCommandManager.argument("b", IntegerArgumentType.integer(0, 255))
										.executes(ctx -> {
											setRouteColor(
												StringArgumentType.getString(ctx, "nama"),
												IntegerArgumentType.getInteger(ctx, "r"),
												IntegerArgumentType.getInteger(ctx, "g"),
												IntegerArgumentType.getInteger(ctx, "b"));
											return 1;
										}))))))
			);
		});
	}

	private void startRecording(MinecraftClient client) {
		if (client.player == null) return;
		if (isRecording) {
			sendFeedback("§e[Route] Perekaman sedang berjalan.");
			return;
		}
		if (!activeRoute.points.isEmpty() && "unsaved".equals(activeRoute.name)) {
			sendFeedback("§e[Route] Rute belum disimpan. Gunakan §f/route save <nama>§e atau §f/route clear§e sebelum mulai lagi.");
			return;
		}
		activeRoute = new RouteData("unsaved");
		displayedRoutes.add(activeRoute);
		lastRecordedPos = null;
		isRecording = true;
		sendFeedback("§a[Route] Mulai merekam jalur baru...");
	}

	private void stopRecording() {
		if (!isRecording) {
			sendFeedback("§e[Route] Tidak sedang merekam.");
			return;
		}
		isRecording = false;
		lastRecordedPos = null;
		sendFeedback("§c[Route] Perekaman berhenti. Total: §e" + activeRoute.points.size()
				+ " titik§c. Garis rute tetap terlihat; gunakan §f/route save <nama>§c untuk menyimpan.");
	}

	private void clearDisplayedRoutes() {
		isRecording = false;
		displayedRoutes.clear();
		activeRoute = new RouteData("unsaved");
		lastRecordedPos = null;
		sendFeedback("§e[Route] Semua rute di layar dibersihkan. File tersimpan tetap aman.");
	}

	private void clearDisplayedRoute(String name) {
		boolean removed = displayedRoutes.removeIf(route -> name.equals(route.name));
		if (!removed) {
			sendFeedback("§e[Route] Rute '§f" + name + "§e' tidak sedang ditampilkan.");
			return;
		}
		if (name.equals(activeRoute.name)) {
			isRecording = false;
			activeRoute = new RouteData("unsaved");
			lastRecordedPos = null;
		}
		sendFeedback("§a[Route] Rute '§f" + name + "§a' dihapus dari layar. File tersimpan tidak dihapus.");
	}

	private void renderRouteLines(WorldRenderContext context) {
		if (displayedRoutes.isEmpty() || context.consumers() == null || context.matrices() == null) return;

		MatrixStack matrices = context.matrices();
		Vec3d cam = context.worldState().cameraRenderState.pos;
		matrices.push();
		matrices.translate(-cam.x, -cam.y, -cam.z);

		MatrixStack.Entry entry = matrices.peek();
		Matrix4f posMatrix = entry.getPositionMatrix();
		VertexConsumer buffer = context.consumers().getBuffer(RenderLayers.LINES);

		for (RouteData route : displayedRoutes) {
			if (route.points.size() < 2) continue;

			for (int i = 0; i < route.points.size() - 1; i++) {
				double[] p1 = route.points.get(i);
				double[] p2 = route.points.get(i + 1);
				float x1 = (float) p1[0];
				float y1 = (float) (p1[1] + 0.15);
				float z1 = (float) p1[2];
				float x2 = (float) p2[0];
				float y2 = (float) (p2[1] + 0.15);
				float z2 = (float) p2[2];
				float dx = x2 - x1;
				float dy = y2 - y1;
				float dz = z2 - z1;
				float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
				if (len < 0.0001f) continue;

				float nx = dx / len;
				float ny = dy / len;
				float nz = dz / len;
				buffer.vertex(posMatrix, x1, y1, z1).color(route.red, route.green, route.blue, 255).normal(entry, nx, ny, nz).lineWidth(routeSettings.routeWidth);
				buffer.vertex(posMatrix, x2, y2, z2).color(route.red, route.green, route.blue, 255).normal(entry, nx, ny, nz).lineWidth(routeSettings.routeWidth);
			}

			drawBeaconMarker(buffer, posMatrix, entry, route.points.get(0), 0, 255, 0);
			drawBeaconMarker(buffer, posMatrix, entry, route.points.get(route.points.size() - 1), 255, 60, 60);
		}
		matrices.pop();
	}

	private void setDisplayedRouteColor(int red, int green, int blue) {
		activeRoute.red = red;
		activeRoute.green = green;
		activeRoute.blue = blue;
		for (RouteData route : displayedRoutes) {
			applyRouteColor(route, red, green, blue);
		}
		sendFeedback("§a[Route] Warna semua rute di layar diubah ke RGB(" + red + ", " + green + ", " + blue + ").");
	}

	private void setRouteColor(String name, int red, int green, int blue) {
		RouteData route = displayedRoutes.stream()
				.filter(displayedRoute -> name.equals(displayedRoute.name))
				.findFirst()
				.orElse(null);
		if (route == null && name.equals(activeRoute.name)) {
			route = activeRoute;
		}
		if (route == null) {
			sendFeedback("§e[Route] Rute '§f" + name + "§e' tidak sedang ditampilkan.");
			return;
		}
		applyRouteColor(route, red, green, blue);
		sendFeedback("§a[Route] Warna rute '§f" + name + "§a' diubah ke RGB(" + red + ", " + green + ", " + blue + ").");
	}

	private void applyRouteColor(RouteData route, int red, int green, int blue) {
		route.red = red;
		route.green = green;
		route.blue = blue;
		if (route.name == null || "unsaved".equals(route.name)) return;

		Path file = ROUTE_DIR.resolve(route.name + ".json");
		if (!Files.exists(file)) return;
		try {
			Files.writeString(file, GSON.toJson(route));
		} catch (IOException e) {
			sendFeedback("§c[Route] Warna berubah di layar, tetapi gagal disimpan: " + e.getMessage());
		}
	}

	private void drawBeaconMarker(VertexConsumer buffer, Matrix4f matrix, MatrixStack.Entry entry, double[] pos, int r, int g, int b) {
		float x = (float) pos[0];
		float y = (float) pos[1];
		float z = (float) pos[2];
		buffer.vertex(matrix, x, y, z).color(r, g, b, 255).normal(entry, 0, 1, 0).lineWidth(routeSettings.beamWidth);
		buffer.vertex(matrix, x, y + routeSettings.beamHeight, z).color(r, g, b, 255).normal(entry, 0, 1, 0).lineWidth(routeSettings.beamWidth);
	}

	private void spawnRouteParticles(MinecraftClient client) {
		if (client.world == null || displayedRoutes.isEmpty()) return;
		Vec3d playerPos = client.player.getEntityPos();
		int emitted = 0;

		for (RouteData route : displayedRoutes) {
			if (route.points.isEmpty()) continue;
			double[] start = route.points.get(0);
			if (isNearPlayer(playerPos, start)) {
				spawnBeamParticle(client, start);
				if (++emitted >= MAX_PARTICLES_PER_UPDATE) return;
			}
			if (route.points.size() > 1) {
				double[] end = route.points.get(route.points.size() - 1);
				if (isNearPlayer(playerPos, end)) {
					spawnBeamParticle(client, end);
					if (++emitted >= MAX_PARTICLES_PER_UPDATE) return;
				}
			}
		}
	}

	private boolean isNearPlayer(Vec3d playerPos, double[] routePoint) {
		double dx = playerPos.x - routePoint[0];
		double dy = playerPos.y - routePoint[1];
		double dz = playerPos.z - routePoint[2];
		return dx * dx + dy * dy + dz * dz <= 48.0 * 48.0;
	}

	private void spawnBeamParticle(MinecraftClient client, double[] pos) {
		double x = pos[0] + (Math.random() - 0.5) * 0.2;
		double y = pos[1] + 0.5 + Math.random() * (routeSettings.beamHeight - 0.5);
		double z = pos[2] + (Math.random() - 0.5) * 0.2;
		client.world.addParticleClient(ParticleTypes.END_ROD, x, y, z, 0.0, 0.015, 0.0);
	}

	private static void loadSettings() {
		if (Files.exists(SETTINGS_FILE)) {
			try {
				RouteSettings loaded = GSON.fromJson(Files.readString(SETTINGS_FILE), RouteSettings.class);
				if (loaded != null) routeSettings = loaded;
			} catch (IOException | RuntimeException e) {
				e.printStackTrace();
			}
		}
		routeSettings.routeWidth = clampFinite(routeSettings.routeWidth, 0.25f, 4.0f, 1.0f);
		routeSettings.beamWidth = clampFinite(routeSettings.beamWidth, 0.5f, 12.0f, 3.0f);
		routeSettings.beamHeight = clampFinite(routeSettings.beamHeight, 4.0f, 64.0f, DEFAULT_BEACON_HEIGHT);
		routeSettings.particleIntervalTicks = Math.max(2, Math.min(40, routeSettings.particleIntervalTicks));
	}

	private static float clampFinite(float value, float min, float max, float fallback) {
		if (!Float.isFinite(value)) return fallback;
		return Math.max(min, Math.min(max, value));
	}

	private static void saveSettings() {
		try {
			Files.writeString(SETTINGS_FILE, GSON.toJson(routeSettings));
		} catch (IOException e) {
			e.printStackTrace();
		}
	}

	private void saveRoute(String name) {
		if (activeRoute.points.isEmpty()) {
			sendFeedback("§c[Route] Tidak ada rute yang bisa disimpan!");
			return;
		}
		activeRoute.name = name;
		Path file = ROUTE_DIR.resolve(name + ".json");
		try {
			Files.writeString(file, GSON.toJson(activeRoute));
			sendFeedback("§a[Route] Rute '§e" + name + "§a' berhasil disimpan (" + activeRoute.points.size() + " titik).");
		} catch (IOException e) {
			sendFeedback("§c[Route] Gagal menyimpan rute: " + e.getMessage());
		}
	}

	private void loadRoute(String name) {
		Path file = ROUTE_DIR.resolve(name + ".json");
		if (!Files.exists(file)) {
			sendFeedback("§c[Route] File rute '§e" + name + "§c' tidak ditemukan.");
			return;
		}
		try {
			RouteData loaded = GSON.fromJson(Files.readString(file), RouteData.class);
			if (loaded != null && loaded.points != null) {
				boolean alreadyDisplayed = displayedRoutes.stream().anyMatch(route -> name.equals(route.name));
				if (alreadyDisplayed) {
					sendFeedback("§e[Route] Rute '§f" + name + "§e' sudah ditampilkan.");
					return;
				}
				loaded.name = name;
				displayedRoutes.add(loaded);
				sendFeedback("§a[Route] Rute '§e" + name + "§a' ditambahkan ke layar (" + loaded.points.size() + " titik).");
			}
		} catch (IOException e) {
			sendFeedback("§c[Route] Gagal memuat rute: " + e.getMessage());
		}
	}

	private void loadAllRoutes() {
		try (Stream<Path> files = Files.list(ROUTE_DIR)) {
			List<String> names = files
					.filter(path -> path.toString().endsWith(".json"))
					.map(path -> path.getFileName().toString().replace(".json", ""))
					.sorted()
					.toList();
			if (names.isEmpty()) {
				sendFeedback("§e[Route] Belum ada rute yang tersimpan.");
				return;
			}
			for (String name : names) {
				loadRoute(name);
			}
		} catch (IOException e) {
			sendFeedback("§c[Route] Gagal membaca folder config.");
		}
	}

	private void deleteRoute(String name) {
		Path file = ROUTE_DIR.resolve(name + ".json");
		try {
			if (Files.deleteIfExists(file)) {
				sendFeedback("§e[Route] Rute '§f" + name + "§e' dihapus.");
			} else {
				sendFeedback("§c[Route] Rute tidak ditemukan.");
			}
		} catch (IOException e) {
			sendFeedback("§c[Route] Gagal menghapus file.");
		}
	}

	private void listRoutes() {
		try (Stream<Path> files = Files.list(ROUTE_DIR)) {
			List<String> names = files
					.filter(p -> p.toString().endsWith(".json"))
					.map(p -> p.getFileName().toString().replace(".json", ""))
					.toList();
			if (names.isEmpty()) {
				sendFeedback("§e[Route] Belum ada rute yang tersimpan.");
			} else {
				sendFeedback("§a[Route] Rute tersimpan: §f" + String.join(", ", names));
			}
		} catch (IOException e) {
			sendFeedback("§c[Route] Gagal membaca folder config.");
		}
	}

	private void sendFeedback(String message) {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.player != null) {
			client.player.sendMessage(Text.literal(message), false);
		}
	}

	public static class RouteData {
		public String name;
		public int red = 0;
		public int green = 255;
		public int blue = 180;
		public List<double[]> points = new ArrayList<>();

		public RouteData(String name) {
			this.name = name;
		}
	}

	private static class RouteSettings {
		private float routeWidth = 1.0f;
		private float beamWidth = 3.0f;
		private float beamHeight = DEFAULT_BEACON_HEIGHT;
		private boolean particlesEnabled = true;
		private int particleIntervalTicks = 8;
	}

	private static class RouteSettingsScreen extends Screen {
		private final Screen parent;

		private RouteSettingsScreen(Screen parent) {
			super(Text.literal("Route Recorder Settings"));
			this.parent = parent;
		}

		@Override
		protected void init() {
			int centerX = width / 2;
			int row1 = height / 2 - 48;
			int row2 = height / 2 - 8;
			int row3 = height / 2 + 32;
			int row4 = height / 2 + 72;

			addStepButtons(centerX, row1, "Lebar route: " + routeSettings.routeWidth,
					() -> routeSettings.routeWidth = clampFinite(routeSettings.routeWidth - 0.25f, 0.25f, 4.0f, 1.0f),
					() -> routeSettings.routeWidth = clampFinite(routeSettings.routeWidth + 0.25f, 0.25f, 4.0f, 1.0f));
			addStepButtons(centerX, row2, "Lebar beam: " + routeSettings.beamWidth,
					() -> routeSettings.beamWidth = clampFinite(routeSettings.beamWidth - 0.5f, 0.5f, 12.0f, 3.0f),
					() -> routeSettings.beamWidth = clampFinite(routeSettings.beamWidth + 0.5f, 0.5f, 12.0f, 3.0f));
			addStepButtons(centerX, row3, "Tinggi beam: " + routeSettings.beamHeight,
					() -> routeSettings.beamHeight = clampFinite(routeSettings.beamHeight - 4.0f, 4.0f, 64.0f, DEFAULT_BEACON_HEIGHT),
					() -> routeSettings.beamHeight = clampFinite(routeSettings.beamHeight + 4.0f, 4.0f, 64.0f, DEFAULT_BEACON_HEIGHT));
			addStepButtons(centerX, row4, "Interval partikel: " + routeSettings.particleIntervalTicks + " tick",
					() -> routeSettings.particleIntervalTicks = Math.min(40, routeSettings.particleIntervalTicks + 2),
					() -> routeSettings.particleIntervalTicks = Math.max(2, routeSettings.particleIntervalTicks - 2));

			addDrawableChild(ButtonWidget.builder(Text.literal("Partikel: " + (routeSettings.particlesEnabled ? "AKTIF" : "MATI")), button -> {
				routeSettings.particlesEnabled = !routeSettings.particlesEnabled;
				saveSettings();
				clearAndInit();
			}).dimensions(centerX - 100, row4 + 24, 200, 20).build());

			addDrawableChild(ButtonWidget.builder(Text.literal("Selesai"), button -> close())
					.dimensions(centerX - 100, row4 + 54, 200, 20).build());
		}

		private void addStepButtons(int centerX, int y, String label, Runnable decrease, Runnable increase) {
			addDrawableChild(ButtonWidget.builder(Text.literal("-"), button -> {
				decrease.run();
				saveSettings();
				clearAndInit();
			}).dimensions(centerX - 120, y, 32, 20).build());
			addDrawableChild(ButtonWidget.builder(Text.literal(label), button -> {})
					.dimensions(centerX - 82, y, 164, 20).build());
			addDrawableChild(ButtonWidget.builder(Text.literal("+"), button -> {
				increase.run();
				saveSettings();
				clearAndInit();
			}).dimensions(centerX + 88, y, 32, 20).build());
		}

		@Override
		public void close() {
			client.setScreen(parent);
		}

		@Override
		public boolean shouldPause() {
			return false;
		}
	}
}