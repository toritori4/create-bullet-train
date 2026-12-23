package com.example.bullettrain.client.ponder;

import com.example.bullettrain.registry.ModItems;
import com.example.bullettrain.track.TransponderBlockEntity;
import com.simibubi.create.AllItems;
import com.simibubi.create.foundation.ponder.CreateSceneBuilder;
import net.createmod.catnip.math.Pointing;
import net.createmod.ponder.api.PonderPalette;
import net.createmod.ponder.api.scene.SceneBuilder;
import net.createmod.ponder.api.scene.SceneBuildingUtil;
import net.createmod.ponder.api.scene.Selection;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * Storyboards for the 4 Create : Bullet Train Ponder tutorials.
 *
 * <p>All scene IDs and sequential text keys match {@code assets/bullet_train/lang/en_us.json}
 * and {@code ja_jp.json} ({@code bullet_train.ponder.<sceneId>.header} and {@code .text_1..N}).
 */
public final class BulletTrainPonderScenes {

    private BulletTrainPonderScenes() {}

    /**
     * Scene 1: High-Speed Slab Track & Continuous Cant Curves.
     */
    public static void highSpeedTrack(SceneBuilder builder, SceneBuildingUtil util) {
        CreateSceneBuilder scene = new CreateSceneBuilder(builder);
        scene.title("high_speed_track", "High-Speed Slab Track & Cant Curves");
        scene.configureBasePlate(0, 0, 9);
        scene.scaleSceneView(0.85f);
        scene.showBasePlate();
        scene.idle(10);

        Selection trackLine = util.select().fromTo(1, 1, 2, 7, 1, 2);
        Selection bogeySel = util.select().position(4, 2, 2);

        scene.world().showSection(trackLine, Direction.DOWN);
        scene.idle(15);

        scene.overlay()
                .showText(75)
                .text("High-Speed Slab Track supports electrified express running up to 80 b/s with continuous cant curves.")
                .placeNearTarget()
                .pointAt(util.vector().topOf(4, 1, 2))
                .attachKeyFrame();
        scene.idle(85);

        scene.overlay()
                .showControls(util.vector().topOf(4, 1, 2), Pointing.DOWN, 55)
                .rightClick()
                .withItem(AllItems.WRENCH.asStack());
        scene.overlay()
                .showOutline(PonderPalette.GREEN, "cant_track", trackLine, 60);
        scene.overlay()
                .showText(80)
                .text("Right-click a curved slab track with a Wrench to open the Cant Configuration screen and bank curves up to 12 degrees.")
                .placeNearTarget()
                .pointAt(util.vector().topOf(4, 1, 2))
                .attachKeyFrame();
        scene.idle(90);

        scene.world().showSection(bogeySel, Direction.DOWN);
        scene.idle(15);
        scene.overlay()
                .showText(80)
                .text("Banking curves raises safe cornering speed without risking derailment or lateral jerk.")
                .placeNearTarget()
                .pointAt(util.vector().centerOf(4, 2, 2))
                .attachKeyFrame();
        scene.idle(90);

        scene.markAsFinished();
    }

    /**
     * Scene 2: M-Bogey Traction Motor, Roof Pantographs & Trackside Regenerative Absorber.
     */
    public static void tractionAndPantograph(SceneBuilder builder, SceneBuildingUtil util) {
        CreateSceneBuilder scene = new CreateSceneBuilder(builder);
        scene.title("traction_and_pantograph", "Motorized Bogeys & Overhead Power Collection");
        scene.configureBasePlate(0, 0, 9);
        scene.scaleSceneView(0.75f);
        scene.showBasePlate();
        scene.idle(10);

        Selection trackLine = util.select().fromTo(1, 1, 2, 7, 1, 2);
        Selection bogeySel = util.select().position(4, 2, 2);
        Selection motorWest = util.select().position(3, 2, 2);
        Selection motorEast = util.select().position(5, 2, 2);
        Selection chassisEnds = util.select().position(2, 2, 2).add(util.select().position(6, 2, 2));
        Selection roofDeck = util.select().fromTo(2, 3, 2, 6, 3, 2);
        Selection pantos = util.select().position(4, 4, 2).add(util.select().position(6, 4, 2));
        Selection catenary = util.select().fromTo(1, 1, 0, 1, 6, 2)
                .add(util.select().fromTo(7, 1, 0, 7, 6, 2));
        Selection absorber = util.select().position(6, 1, 0);

        scene.world().showSection(trackLine, Direction.DOWN);
        scene.idle(10);
        scene.world().showSection(bogeySel, Direction.DOWN);
        scene.idle(15);

        scene.world().showSection(motorWest, Direction.EAST);
        scene.world().showSection(motorEast, Direction.WEST);
        scene.idle(15);
        scene.overlay()
                .showOutline(PonderPalette.INPUT, "m_bogey", util.select().fromTo(3, 2, 2, 5, 2, 2), 75);
        scene.overlay()
                .showText(85)
                .text("Place a Traction Motor directly adjacent to the front or rear longitudinal face of a bogey to convert it into a Motorized (M) Bogey.")
                .placeNearTarget()
                .pointAt(util.vector().centerOf(4, 2, 2))
                .attachKeyFrame();
        scene.idle(95);

        scene.world().showSection(chassisEnds, Direction.DOWN);
        scene.world().showSection(roofDeck, Direction.DOWN);
        scene.world().showSection(pantos, Direction.DOWN);
        scene.idle(15);
        scene.world().showSection(catenary, Direction.DOWN);
        scene.idle(10);

        Vec3 wireA = util.vector().of(1.5, 6.4, 2.5);
        Vec3 wireB = util.vector().of(7.5, 6.4, 2.5);
        scene.overlay().showBigLine(PonderPalette.OUTPUT, wireA, wireB, 140);
        scene.overlay()
                .showText(85)
                .text("Mount a Pantograph anywhere on the roof. Its single-arm head tracks overhead catenary height and feeds every Traction Motor on the consist.")
                .placeNearTarget()
                .pointAt(util.vector().centerOf(4, 4, 2))
                .attachKeyFrame();
        scene.idle(95);

        scene.world().showSection(absorber, Direction.DOWN);
        scene.idle(10);
        scene.overlay()
                .showOutline(PonderPalette.GREEN, "absorber", absorber, 75);
        scene.overlay()
                .showText(85)
                .text("Connect a Regenerative Absorber to your substation bus to sink surplus regenerative braking energy and prevent overvoltage trips.")
                .placeNearTarget()
                .pointAt(util.vector().topOf(6, 1, 0))
                .attachKeyFrame();
        scene.idle(95);

        scene.markAsFinished();
    }

    /**
     * Scene 3: Tilting Bogeys & Train Computer (128 RPM + Backup UPS).
     */
    public static void tiltingAndComputer(SceneBuilder builder, SceneBuildingUtil util) {
        CreateSceneBuilder scene = new CreateSceneBuilder(builder);
        scene.title("tilting_and_computer", "Tilting Bogeys & Onboard Train Computer");
        scene.configureBasePlate(0, 0, 9);
        scene.scaleSceneView(0.85f);
        scene.showBasePlate();
        scene.idle(10);

        Selection trackLine = util.select().fromTo(1, 1, 2, 7, 1, 2);
        Selection hsBogey = util.select().position(2, 2, 2);
        Selection passiveBogey = util.select().position(4, 2, 2);
        Selection activeBogey = util.select().position(6, 2, 2);
        Selection kineticRow = util.select().fromTo(2, 1, 0, 5, 1, 0).add(util.select().position(4, 1, 1));
        Selection computerPos = util.select().position(4, 1, 0);
        Selection backupPos = util.select().position(4, 1, 1).add(util.select().position(5, 1, 0));

        scene.world().showSection(trackLine, Direction.DOWN);
        scene.idle(10);
        scene.world().showSection(hsBogey, Direction.DOWN);
        scene.world().showSection(passiveBogey, Direction.DOWN);
        scene.world().showSection(activeBogey, Direction.DOWN);
        scene.idle(15);

        scene.overlay().showOutline(PonderPalette.BLUE, "passive_b", passiveBogey, 75);
        scene.overlay().showOutline(PonderPalette.GREEN, "active_b", activeBogey, 75);
        scene.overlay()
                .showText(85)
                .text("Passive Tilting Bogeys lean naturally into curves (up to 8 degrees), while Active Tilting Bogeys lean up to 10 degrees under computer control.")
                .placeNearTarget()
                .pointAt(util.vector().centerOf(5, 2, 2))
                .attachKeyFrame();
        scene.idle(95);

        scene.world().showSection(kineticRow, Direction.SOUTH);
        scene.world().setKineticSpeed(util.select().fromTo(2, 1, 0, 5, 1, 0), 128);
        scene.idle(15);

        scene.overlay().showOutline(PonderPalette.FAST, "train_comp", computerPos, 75);
        scene.overlay()
                .showText(85)
                .text("Supply the Train Computer with 128 RPM from any face to unlock full Digital ATC, precision ATO station stopping, and active tilt.")
                .placeNearTarget()
                .pointAt(util.vector().topOf(4, 1, 0))
                .attachKeyFrame();
        scene.idle(95);

        scene.overlay().showOutline(PonderPalette.OUTPUT, "ups_backup", backupPos, 75);
        scene.overlay()
                .showText(85)
                .text("Pair it with a Compact UPS or Flywheel for backup ride-through during brief power dips before the failsafe emergency brake triggers.")
                .placeNearTarget()
                .pointAt(util.vector().topOf(4, 1, 1))
                .attachKeyFrame();
        scene.idle(95);

        scene.markAsFinished();
    }

    /**
     * Scene 4: Bidirectional ATC Transponder & Catenary Stringer (12-Step Height).
     */
    public static void transponderAndStringer(SceneBuilder builder, SceneBuildingUtil util) {
        CreateSceneBuilder scene = new CreateSceneBuilder(builder);
        scene.title("transponder_and_stringer", "Bidirectional ATC & Catenary Stringer");
        scene.configureBasePlate(0, 0, 9);
        scene.scaleSceneView(0.75f);
        scene.showBasePlate();
        scene.idle(10);

        Selection trackLine = util.select().fromTo(1, 1, 2, 7, 1, 2);
        Selection transA = util.select().position(4, 1, 1);
        Selection transB = util.select().position(4, 1, 3);
        Selection polesAndHolders = util.select().fromTo(1, 1, 0, 1, 6, 2)
                .add(util.select().fromTo(7, 1, 0, 7, 6, 2));

        scene.world().showSection(trackLine, Direction.DOWN);
        scene.idle(10);

        scene.world().showSection(transA, Direction.DOWN);
        scene.idle(12);
        scene.overlay().showOutline(PonderPalette.INPUT, "trans_a", transA, 70);
        scene.overlay()
                .showText(80)
                .text("Link an ATC/ATO Transponder to a track to display a directional arrow plate and enforce TSR speed limits, stop/pass modes, or dead sections.")
                .placeNearTarget()
                .pointAt(util.vector().topOf(4, 1, 1))
                .attachKeyFrame();
        scene.idle(90);

        scene.world().showSection(transB, Direction.DOWN);
        scene.world().modifyBlockEntityNBT(transA, TransponderBlockEntity.class, nbt -> nbt.putString("Overlay", "DUAL"));
        scene.idle(12);
        scene.overlay().showOutline(PonderPalette.GREEN, "trans_b", transB, 70);
        scene.overlay()
                .showText(80)
                .text("Place a second Transponder facing the opposite direction on the same track position to enable bidirectional single-track ATC protection.")
                .placeNearTarget()
                .pointAt(util.vector().topOf(4, 1, 3))
                .attachKeyFrame();
        scene.idle(90);

        scene.overlay()
                .showControls(util.vector().topOf(1, 1, 2), Pointing.DOWN, 45)
                .rightClick()
                .withItem(new ItemStack(ModItems.CATENARY_STRINGER.get()));
        scene.idle(25);
        scene.overlay()
                .showControls(util.vector().topOf(7, 1, 2), Pointing.DOWN, 45)
                .rightClick()
                .withItem(new ItemStack(ModItems.CATENARY_STRINGER.get()));
        scene.world().showSection(polesAndHolders, Direction.DOWN);
        scene.idle(10);

        Vec3 wireStart = util.vector().of(1.5, 6.4, 2.5);
        Vec3 wireEnd = util.vector().of(7.5, 6.4, 2.5);
        scene.overlay().showBigLine(PonderPalette.OUTPUT, wireStart, wireEnd, 150);
        scene.overlay()
                .showText(85)
                .text("Right-click start and end tracks with the Catenary Stringer to deploy poles, holders, and copper catenary up to 256 blocks along curves.")
                .placeNearTarget()
                .pointAt(util.vector().of(4.5, 6.4, 2.5))
                .attachKeyFrame();
        scene.idle(95);

        scene.overlay()
                .showControls(util.vector().centerOf(4, 3, 2), Pointing.DOWN, 60)
                .whileSneaking()
                .scroll()
                .withItem(new ItemStack(ModItems.CATENARY_STRINGER.get()));
        scene.overlay()
                .showText(85)
                .text("Hold Sneak and Scroll (or Sneak-Right-Click air) to pick from 12 wire heights (+5.03 b to +10.38 b), air sections, or Undo.")
                .placeNearTarget()
                .pointAt(util.vector().of(4.5, 6.4, 2.5))
                .attachKeyFrame();
        scene.idle(95);

        scene.markAsFinished();
    }
}
