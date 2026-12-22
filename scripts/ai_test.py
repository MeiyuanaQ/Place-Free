#!/usr/bin/env python3
"""Unified headless test controller for placefree.

Sole entry point for model-driven tests (issue 01: headless GameTest smoke,
issue 02: trustworthy and diagnosable automated results, issue 03: bounded runs
and owned process-tree cleanup). Runs the real NeoForge GameTestServer through
the existing Gradle wrapper in its own session, reconciles gametest.xml and the
game-side completion.json marker into a four-state result.json, and keeps the
raw console log. Only Python 3 standard library; no game behavior assertions live
here. Controlled fault injection (--inject) exercises the failure classifications;
the game-side injection code lives only in the isolated gametest source set.
"""

import argparse
import copy
import datetime
import json
import math
import os
import pathlib
import re
import shutil
import signal
import subprocess
import sys
import threading
import time
import uuid
import xml.etree.ElementTree as ET

REPO_ROOT = pathlib.Path(__file__).resolve().parents[1]
RUNS_DIR = REPO_ROOT / "build" / "ai-test-harness" / "runs"
TEMPLATE = REPO_ROOT / "src" / "gametest" / "gameteststructures" / "basic_block_placement.snbt"

# Every run is bounded. 300 seconds covers a cold Gradle/NeoForge start; fault
# injection and tests use short limits. Shutdown is requested with SIGTERM first.
DEFAULT_TIMEOUT_SECONDS = 300.0
DEFAULT_SHUTDOWN_GRACE_SECONDS = 5.0
POLL_INTERVAL_SECONDS = 0.1

# Controlled fault injections accepted by the unified entry point. Game-side modes
# (assertion-failure, abnormal-exit, timeout, exit-conflict) trigger inside the
# gametest source set; artifact modes corrupt collected files after the process ends.
INJECTION_MODES = (
    "assertion-failure",
    "abnormal-exit",
    "timeout",
    "missing-result",
    "incomplete-result",
    "missing-completion",
    "exit-conflict",
)


def headless_visual_checks():
    """Fresh not-applicable visual items; headless GameTests never inspect pixels."""
    return [
        {
            "id": "block_placement_appearance",
            "status": "not_applicable",
            "reason": "Headless GameTest performs no visual inspection",
        }
    ]


# Expected placement tests. Test IDs follow GameTestRegistry.turnMethodIntoTestFunction:
# @PrefixGameTestTemplate(false) strips the class prefix from BOTH template and test
# name, so the test ID is the bare lowercased method name (NeoForge 21.1.268).
# Each GameTest testcase maps to one manifest assertion that aggregates the
# in-game world checks listed in its description; the JUnit failure message
# names the specific check that failed.
EXPECTED_TESTS = [
    {
        "id": "creative_block_item_is_recorded",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_creative_block_item_is_recorded",
                "description": "Place creative stone on a fractional top-face hit and observe one stored record",
            }
        ],
        "assertions": [
            {
                "id": "placement_recorded",
                "description": "Exactly one placement is stored with the hand-computed 1/64 center and the stone default state; the template stone and the air above it stay unchanged and the held stack is not consumed",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "vanilla_block_orientation_is_preserved",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_vanilla_block_orientation_is_preserved",
                "description": "Place creative furnace while facing south and observe the vanilla placement state",
            }
        ],
        "assertions": [
            {
                "id": "orientation_preserved",
                "description": "The stored furnace state faces NORTH, as derived by getStateForPlacement",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "survival_block_item_is_recorded_and_consumed",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_survival_block_item_is_recorded_and_consumed",
                "description": "Place survival stone twice on fractional top-face hits, starting with a hand count of 2",
            }
        ],
        "assertions": [
            {
                "id": "survival_placement_consumes_one",
                "description": "Both placements are stored; the first consumes exactly one item (count 2 -> 1) and the second empties the hand; the template stone and the air above it stay unchanged",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "survival_failed_placement_does_not_consume",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_survival_failed_placement_does_not_consume",
                "description": "Request a survival BLOCK placement while holding an apple (non-BlockItem form mismatch)",
            }
        ],
        "assertions": [
            {
                "id": "failed_placement_keeps_stack",
                "description": "The placement is rejected, writes no storage and leaves the held apple count of 3 unchanged",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "adventure_and_spectator_block_placement_is_rejected",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_adventure_and_spectator_block_placement_is_rejected",
                "description": "Repeat the valid stone request with an adventure and a spectator player",
            }
        ],
        "assertions": [
            {
                "id": "restricted_modes_rejected",
                "description": "Neither mode stores a placement or changes the held stack",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "non_block_items_place_as_item_stacks",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_non_block_items_place_as_item_stacks",
                "description": "Place survival apples with hand counts 1, 5 and 64 on fractional top-face hits while a second apple stack sits in inventory slot 1, then left-click break the last placement with a survival player",
            }
        ],
        "assertions": [
            {
                "id": "item_counts_and_slot_consumption",
                "description": "Each placement is an ItemPlacement carrying the actual hand count, consumes exactly that hand stack, leaves the slot-1 stack of 7 untouched, writes one layer entry, and the survival break returns the whole stored stack to the inventory",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "pointed_placement_breaks_before_vanilla_block",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_pointed_placement_breaks_before_vanilla_block",
                "description": "Aim a creative mock player at a furnace placement sharing the support stone's cell and break through the shared service",
            }
        ],
        "assertions": [
            {
                "id": "pick_priority_and_precise_removal",
                "description": "The shared targeting ray prefers the co-located placement over the vanilla stone hit; the break removes exactly that record while the bystander placement and the stone support stay",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "placement_against_placement_face_does_not_pass_through",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_placement_against_placement_face_does_not_pass_through",
                "description": "Aim a creative mock player straight down at a furnace placement sharing the support stone's cell and request placement through the server ray entry",
            }
        ],
        "assertions": [
            {
                "id": "placement_surface_wins",
                "description": "The new placement center sits one block above the existing placement instead of passing through to the support stone's face; exactly one record is added and the support stays",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "eye_inside_placement_uses_downward_exit_face",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_eye_inside_placement_uses_downward_exit_face",
                "description": "Aim a creative mock player straight down from inside a furnace placement floating in the cell above the support and request placement through the server ray entry",
            }
        ],
        "assertions": [
            {
                "id": "exit_face_surface_wins",
                "description": "The eye-inside containment hit clips to the downward exit face so the new center sits one block below the existing placement instead of duplicating it; exactly one record is added and the support stays",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "placement_with_no_block_behind_still_places_on_face",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_placement_with_no_block_behind_still_places_on_face",
                "description": "Aim a creative mock player horizontally at the east face of a furnace floating high above the arena so the through-ray exits to open sky and request placement through the server ray entry",
            }
        ],
        "assertions": [
            {
                "id": "miss_behind_surface_wins",
                "description": "With a vanilla MISS behind the placement the shared ray still places against its east face one block east of the existing center; exactly one record is added and the support stays",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "creative_break_removes_without_drops",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_creative_break_removes_without_drops",
                "description": "Creatively break a stone placement above the support, then repeat STOP and START requests",
            }
        ],
        "assertions": [
            {
                "id": "creative_no_drop",
                "description": "No item entity spawns (creative breaks only destroy); repeated STOP/START neither remove another record nor spawn a drop",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "survival_break_follows_vanilla_rules",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_survival_break_follows_vanilla_rules",
                "description": "Drive nine survival mock players through START/STOP: hardness/tool sessions (stone, obsidian, bare hand, early STOP, tool swap) then the vanilla loot chain (silk touch, correct-tool gate, fortune, XP)",
            }
        ],
        "assertions": [
            {
                "id": "survival_hardness_tool_and_loot",
                "description": "Only the diamond-pickaxe stone target breaks at the hardness delay and drops exactly one cobblestone while costing one durability; obsidian, bare hand, early STOP and tool swap keep their records; silk touch drops stone, bare-hand stone breaks with no drops, fortune III drops 1-4 coal, diamond ore drops one diamond and XP orbs",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "placement_roundtrips_through_chunk_nbt",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_placement_roundtrips_through_chunk_nbt",
                "description": "Write placements to chunk NBT, read them back through repeated reads and ProtoChunk-to-LevelChunk promotion, and inspect the support cell",
            }
        ],
        "assertions": [
            {
                "id": "placement_nbt_roundtrip",
                "description": "Placements are written to chunk NBT under neoforge:attachments and restored with identical centers and states through repeated reads and ProtoChunk-to-LevelChunk promotion; placement marks the chunk unsaved and no anchor block or host cell appears",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "item_geometry_roundtrips_through_chunk_nbt",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_item_geometry_roundtrips_through_chunk_nbt",
                "description": "Place a measured-geometry apple and a legacy snapshot-less apple through the service hit path, write the chunk NBT and read it back through repeated reads and ProtoChunk-to-LevelChunk promotion",
            }
        ],
        "assertions": [
            {
                "id": "item_geometry_nbt_roundtrip",
                "description": "The measured entry carries a geometry compound with half extents 0.25/0.125/0.0625 and unit 1.0; the legacy entry omits geometry; both records restore equal, geometry snapshot included, through repeated reads and promotion",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "removed_placement_does_not_resurrect",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_removed_placement_does_not_resurrect",
                "description": "Break a placement, reload the chunk NBT with its remembered outline, break the survivor, clear both outlines and verify no entries remain at the broken centers",
            }
        ],
        "assertions": [
            {
                "id": "removal_persisted",
                "description": "Breaking removes the real record but persists a remembered outline at the same center; reload never resurrects the real placement, the survivor roundtrips unchanged, clearing both outlines leaves no entry at either broken center, and every removal marks the chunk unsaved",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "empty_layer_writes_no_attachment",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_empty_layer_writes_no_attachment",
                "description": "Break the only placement of an isolated chunk column, observe its remembered outline in the chunk NBT, clear the outline, then write and read again",
            }
        ],
        "assertions": [
            {
                "id": "empty_layer_omitted",
                "description": "An isolated chunk holds exactly its one placement before the break; the break persists a remembered outline, and only after clearing it does the layer write no placement attachment key and restore no attachment, with each removal marking the chunk unsaved",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "depth_offset_center_roundtrips_through_chunk_nbt",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_depth_offset_center_roundtrips_through_chunk_nbt",
                "description": "Place stone with a +0.125 depth offset on a fractional top-face hit, write the chunk NBT and read it back through repeated reads and ProtoChunk-to-LevelChunk promotion",
            }
        ],
        "assertions": [
            {
                "id": "depth_nbt_roundtrip",
                "description": "The depth-offset center (y unit 104, eight lattice steps above the flush 96) is written under neoforge:attachments and restored identically through repeated reads and promotion; the chunk is marked unsaved and the vanilla support stays unchanged",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "online_players_receive_same_placement_and_break",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_online_players_receive_same_placement_and_break",
                "description": "Log in two real ServerPlayers with capturing connections, place and creatively break a stone through the server ray entry, and inspect both clients' S2C streams",
            }
        ],
        "assertions": [
            {
                "id": "online_sync_consistent",
                "description": "The requester and the other online client each receive the identical BlockPlacedPayload and BlockBrokenPayload for the hand-computed center; storage holds exactly one record then none, and the support stone stays",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "placing_broadcasts_vanilla_place_sound",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_placing_broadcasts_vanilla_place_sound",
                "description": "Log in two real ServerPlayers with capturing connections and place a stone through the server ray entry, then inspect both clients' S2C sound packets",
            }
        ],
        "assertions": [
            {
                "id": "place_sound_synced",
                "description": "The placer and the other online client each receive exactly one ClientboundSoundPacket at the hand-computed placement center carrying the vanilla stone place sound on the BLOCKS source with (volume+1)/2 volume and pitch*0.8",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "joining_player_receives_full_chunk_snapshot",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_joining_player_receives_full_chunk_snapshot",
                "description": "Place two stacked stones while one player is online, then log in a second player and wait for its chunk snapshot before breaking the upper stone",
            }
        ],
        "assertions": [
            {
                "id": "join_snapshot_complete",
                "description": "The joining client's ChunkPlacementsPayload carries exactly the two placements in order; the post-join break reaches it as a BlockBrokenPayload and only the lower record survives in storage",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "reconnecting_player_restores_current_scene",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_reconnecting_player_restores_current_scene",
                "description": "Log in two players, place a stone, log the bystander out through PlayerList.remove, change the scene while it is offline, then reconnect it with the same profile",
            }
        ],
        "assertions": [
            {
                "id": "reconnect_snapshot_current",
                "description": "The disconnected connection receives nothing further; the reconnecting client's snapshot equals exactly the current layer (no replayed increments) and the remaining online client still received the offline-window placement",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "forged_placement_requests_leave_no_ghosts",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_forged_placement_requests_leave_no_ghosts",
                "description": "With two real players online, drive the server placement entry with a sapling on invalid stone support, an out-of-reach MISS aim, an apple BLOCK-form mismatch and an adventure player",
            }
        ],
        "assertions": [
            {
                "id": "forged_placement_no_ghost",
                "description": "Every forged request is rejected, writes no storage, broadcasts no BlockPlacedPayload and plays no place sound on either the requester or the other online client; the support stone stays",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "forged_break_sessions_never_commit_or_broadcast",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_forged_break_sessions_never_commit_or_broadcast",
                "description": "Seed a survival furnace target and drive STOP-without-START, early STOP, turned-away STOP and tool-swapped STOP through the server break entries with two real players online",
            }
        ],
        "assertions": [
            {
                "id": "forged_break_no_ghost",
                "description": "No forged session commits a break; the target stays stored and neither client receives any BlockBrokenPayload; the support stone stays",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "depth_adjusted_placement_is_server_computed_and_broadcast",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_depth_adjusted_placement_is_server_computed_and_broadcast",
                "description": "With two real players online, aim at the support and request placement with a +0.125 depth parameter through the server ray-re-pick path",
            }
        ],
        "assertions": [
            {
                "id": "depth_placement_broadcast",
                "description": "The server applies the depth along its own re-picked UP normal: both connections receive one identical BlockPlacedPayload at the hand-computed offset center (y unit 104) and the chunk stores exactly that record",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "multiple_placements_and_vanilla_block_coexist_in_one_cell",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_multiple_placements_and_vanilla_block_coexist_in_one_cell",
                "description": "Put a vanilla stone in the cell above the support and place two stone records through the synthetic-hit entry at fractional top-face hits (0.31,0.19) and (0.8,0.7) that both anchor in that cell",
            }
        ],
        "assertions": [
            {
                "id": "multi_placement_coexists_with_vanilla",
                "description": "Both records are stored with the distinct hand-computed 1/64 centers (20,96,12) and (51,96,45), the snapshot grows by exactly two, the co-located vanilla stone and the support stone stay, and the grid above the cell is unchanged (no grid writes)",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "breaking_one_coexisting_placement_keeps_the_other_and_the_vanilla_block",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_breaking_one_coexisting_placement_keeps_the_other_and_the_vanilla_block",
                "description": "With a vanilla stone and two co-located placements in one cell, aim a creative mock player straight down at the first placement's center x/z and break through the shared service",
            }
        ],
        "assertions": [
            {
                "id": "overlap_break_keeps_other_and_vanilla",
                "description": "The break commits exactly the aimed first record (the nearer/topmost overlap-region target), the second record remains, the snapshot shrinks by one, and the co-located vanilla stone and the support stone are untouched",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "slab_top_hit_uses_real_collision_shape",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_slab_top_hit_uses_real_collision_shape",
                "description": "Swap the support for a bottom oak slab, aim straight down at its center from below the arena lid, take the vanilla pick and place through the server ray entry",
            }
        ],
        "assertions": [
            {
                "id": "slab_real_shape_top_and_center",
                "description": "The vanilla pick is an UP BlockHitResult on the support at y=supportY+0.5 (the real slab collision top, not a full cube), and the ray-entry placement stores the hand-computed center (32,64,32); the slab stays",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "stair_top_hit_uses_real_collision_shape",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_stair_top_hit_uses_real_collision_shape",
                "description": "Swap the support for default north-facing stone stairs, aim straight down at z+0.25 on the full-height back half from below the arena lid, take the vanilla pick and place through the server ray entry",
            }
        ],
        "assertions": [
            {
                "id": "stair_real_shape_top_and_center",
                "description": "The vanilla pick is an UP BlockHitResult on the support at y=supportY+1.0 (the real stair back-half top), and the ray-entry placement stores the hand-computed center (32,96,16); the stairs stay",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "fence_top_hit_uses_real_shape",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_fence_top_hit_uses_real_shape",
                "description": "Swap the support for an oak fence, aim straight down at the post center from below the arena lid, take the vanilla pick and place through the server ray entry",
            }
        ],
        "assertions": [
            {
                "id": "fence_real_shape_top_and_center",
                "description": "Entity.pick clips the OUTLINE shape, whose fence post top is supportY+1.0 (collision is 1.5): the vanilla pick is an UP BlockHitResult on the support at y=supportY+1.0 and the ray-entry placement stores the hand-computed center (32,96,32); the fence stays",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "coexisting_records_roundtrip_through_chunk_nbt",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_coexisting_records_roundtrip_through_chunk_nbt",
                "description": "With a vanilla stone sharing one cell, write two distinct-center placement records to chunk NBT and read them back through repeated reads and ProtoChunk-to-LevelChunk promotion",
            }
        ],
        "assertions": [
            {
                "id": "coexisting_records_nbt_roundtrip",
                "description": "Both co-located records are written under neoforge:attachments and restored with identical centers and stone states through repeated reads and promotion, placement marks the chunk unsaved, and the co-located vanilla stone plus the support stone survive the roundtrip",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "full_block_placement_supports_standing_entity",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_full_block_placement_supports_standing_entity",
                "description": "Open the arena lid, add a full-block placement in the air cell above the support, sweep an entity-sized box down onto its top and drop a real armor stand from 0.5 above",
            }
        ],
        "assertions": [
            {
                "id": "full_block_standing_support",
                "description": "Entity.collideBoundingBox clamps the 1-block fall to (0,-0.1,0) at the placement top supportY+2, the armor stand rests onGround exactly at supportY+2 after 20 ticks, and the placement cell stays air in the vanilla grid (no anchor block)",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "rotated_and_scaled_placements_collide_near_exact_obb",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_rotated_and_scaled_placements_collide_near_exact_obb",
                "description": "Probe a 45-degree-yaw full-scale placement with level.noCollision boxes and its exact bounds, then swap it for a half-scale identity placement and probe its faces and standing response",
            }
        ],
        "assertions": [
            {
                "id": "irregular_collision_within_one_sixteenth",
                "description": "The 45-degree OBB bounds are center +/- (0.70710678,0.5,0.70710678); the voxel shape collides 0.49 along the face normal and is empty at 0.56 (boundary within 1/16 of the exact face at 0.5), the bounding-box corner the OBB misses stays empty, and the half-scale box collides at its center, is empty 0.01 past its top and x face, and clamps a fall to (0,-0.1,0) at supportY+1.75",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "arrow_is_blocked_by_placement_collision_shape",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_arrow_is_blocked_by_placement_collision_shape",
                "description": "Open the arena lid, add a full-block placement in the air cell above the support, spawn a real arrow at supportY+3.2 with downward delta movement and let it tick",
            }
        ],
        "assertions": [
            {
                "id": "arrow_blocked_at_placement_top",
                "description": "After 10 ticks the arrow is stuck (not pickable, the 1.21.1 inGround signal) resting at exactly supportY+2.05 on the placement voxel top instead of falling through to the support stone, with no sideways drift, and the placement cell stays air in the vanilla grid",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "rotated_face_pick_and_place_against_center",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_rotated_face_pick_and_place_against_center",
                "description": "Add a 45-degree-yaw placement, aim a mock player from the free cell corner along the diagonal at its rotated face, take the vanilla pick and the exact-OBB placement pick, then place an identity unit block against the strike",
            }
        ],
        "assertions": [
            {
                "id": "rotated_face_exact_pick_and_flush_center",
                "description": "The exact pick strikes the rotated face at (sx+0.14644661, sy+1.5, sz+0.14644661) with outward normal (-0.70710678,0,-0.70710678) and distanceSquared 0.01860390, and placeAgainst quantizes the flush center to (sx*64-23, sy*64+96, sz*64-23)",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "voxel_collision_and_exact_pick_agree_within_one_sixteenth",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_voxel_collision_and_exact_pick_agree_within_one_sixteenth",
                "description": "Add a 45-degree-yaw placement and cast the same diagonal ray through the exact-OBB pick and a physics COLLIDER level.clip",
            }
        ],
        "assertions": [
            {
                "id": "voxel_and_exact_strikes_agree",
                "description": "The COLLIDER clip strikes the voxel cell entry at (sx+0.125, sy+1.5, sz+0.125) while the exact pick strikes (sx+0.14644661, sy+1.5, sz+0.14644661); the two strikes are 0.03033009 apart, within 1/16 of a block",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "straddling_placement_collides_only_inside_its_outline",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_straddling_placement_collides_only_inside_its_outline",
                "description": "Open the arena lid and add a unit placement centered at supportY+1.75 so its box spans supportY+1.25..supportY+2.25 across two vanilla cells, then probe the empty part of each straddled cell, the interior, and a fall onto the top face",
            }
        ],
        "assertions": [
            {
                "id": "straddled_cells_stay_enterable_outside_the_outline",
                "description": "level.noCollision is true for the empty bottom of cell supportY+1 (1.05..1.15) and the empty top of cell supportY+2 (2.35..2.45), false inside the placement (1.5..1.6), both cells stay air in the vanilla grid, and collideBoundingBox clamps the fall flush to (0,-0.1,0) at the top face supportY+2.25",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "flush_contact_with_placement_face_does_not_suffocate",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_flush_contact_with_placement_face_does_not_suffocate",
                "description": "Open the arena lid, add a half-scale placement whose -x face sits at supportX+0.625 off the integer grid, and move a mock player to 0.025 short of the face, flush against it, and 0.1 inside it, scanning the LocalPlayer.suffocatesAt probe column at each position",
            }
        ],
        "assertions": [
            {
                "id": "flush_contact_is_not_suffocation",
                "description": "collidesWithSuffocatingBlock over the hand-built probe column is false at 0.025 short and flush (touching is not inside), true at 0.1 penetration, and collideBoundingBox clamps a +0.5 advance to exactly 0.025 at the face",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "axis_aligned_step_depth_moves_center_along_normal",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_axis_aligned_step_depth_moves_center_along_normal",
                "description": "Place stone on the shared fractional top-face hit with +0.125 and -0.0625 step depths through the explicit-hit server path",
            }
        ],
        "assertions": [
            {
                "id": "step_depth_centers",
                "description": "The centers move only along the face normal to the hand-computed y units 104 and 92 (x/z stay 20/12); exactly the two records are stored and the vanilla support and host cell stay unchanged",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "sub_lattice_fine_depth_snaps_to_sixty_fourth",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_sub_lattice_fine_depth_snaps_to_sixty_fourth",
                "description": "Place stone with fine depths 0.0375, 0.025 and 0.015625 on the shared fractional top-face hit",
            }
        ],
        "assertions": [
            {
                "id": "fine_depth_quantization",
                "description": "0.0375 and 0.025 both round to y unit 98 while the 1/64 notch 0.015625 lands exactly at 97, one unit above the flush 96; exactly the two fine records plus the notch record are stored in insertion order",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "oblique_face_depth_pushes_along_exact_normal",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_oblique_face_depth_pushes_along_exact_normal",
                "description": "Seed a 45-degree yaw target, aim at its oblique face from the free-cell corner and place through the ray-re-pick path with depths 0.25, 0.5 and a depth-0 control",
            }
        ],
        "assertions": [
            {
                "id": "oblique_depth_centers",
                "description": "The pick proves the exact strike and diagonal normal; the centers quantize to the hand-computed x/z units -34, -45 and -23 (y unit 96) along that normal, and exactly the three records are stored in insertion order",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "forged_depth_is_clamped_and_sanitized",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_forged_depth_is_clamped_and_sanitized",
                "description": "Request placements with forged depths +1.0E9, -1.0E9, NaN and +Infinity on the centered top-face hit",
            }
        ],
        "assertions": [
            {
                "id": "depth_trust_boundary",
                "description": "Finite forgeries clamp to +/-64 blocks (y units 4192 and -4000) and non-finite depths sanitize to the flush center (y unit 96); exactly the four records are stored and the vanilla support stays",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "depth_follows_the_new_face_after_reaiming",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_depth_follows_the_new_face_after_reaiming",
                "description": "Place with depth 0.125 on the fractional top-face hit, then re-aim at the support's DOWN face and place again with the same retained depth",
            }
        ],
        "assertions": [
            {
                "id": "depth_follows_current_normal",
                "description": "The first center sits at units (20, 104, 12) along UP; the re-aimed center at (32, -40, 32) along DOWN, proving the offset follows the current face normal rather than a stored direction; exactly the two records are stored and the vanilla support stays",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "per_axis_rotation_tilts_support_and_keeps_transform",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_per_axis_rotation_tilts_support_and_keeps_transform",
                "description": "Place stone through the explicit-hit server path with 45-degree rotations about X, Y and Z on the centered top-face hit",
            }
        ],
        "assertions": [
            {
                "id": "per_axis_rotation_centers",
                "description": "X45 and Z45 tilt the support to 0.5*(cos45+cos45) = 0.70710678 and quantize to y unit 109 while Y45 keeps the flush y unit 96 (x/z stay 32); each record keeps its exact rotation at scale 1, exactly the three records are stored in insertion order with the shared tilt center distinguished by transform, and the vanilla support and host cell stay unchanged",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "combined_rotation_composes_rz_ry_rx",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_combined_rotation_composes_rz_ry_rx",
                "description": "Place stone with the combined (45,45,0) rotation, inspect the exact OBB bounds, then open the arena lid and pick straight down at the +Y face from eye (sx+0.7, sy+3.2, sz+0.7)",
            }
        ],
        "assertions": [
            {
                "id": "combined_rotation_geometry",
                "description": "The center quantizes to y unit 109 and the bounds reach +/- (0.85355339, 0.70710678, 0.85355339) around the quantized center, pinning R = Rz*Ry*Rx (the reversed composition swaps the X/Y extents); the straight-down pick strikes the +Y face at (sx+0.7, sy+2.12738907, sz+0.7) with outward normal (0.5, 0.70710678, 0.5)",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "rotation_and_depth_compose_along_face_normal",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_rotation_and_depth_compose_along_face_normal",
                "description": "Place stone with X45 rotation and depths +0.125 and -0.0625 on the centered top-face hit through the explicit-hit server path",
            }
        ],
        "assertions": [
            {
                "id": "rotation_depth_composition",
                "description": "The rotated support 0.70710678 is computed first, then depth moves along the world UP normal before quantization: y units 117 and 105 (x/z stay 32); exactly the two records are stored in insertion order and the vanilla support and host cell stay unchanged",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "forged_rotation_snaps_to_grid",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_forged_rotation_snaps_to_grid",
                "description": "Request placements with forged rotations NaN, +Infinity, 7, 10, -15 and 1e9 degrees about X on the centered top-face hit",
            }
        ],
        "assertions": [
            {
                "id": "rotation_trust_boundary",
                "description": "Non-finite angles sanitize to 0, finite angles normalize to [0,360) and snap to the nearest 1 degree (7->7, 10->10, -15->345, 1e9->280); the sanitized angle drives geometry: the two zero records stay at the flush center (32,96,32), 7 tilts the support to 0.55720775 at y unit 100, 10 and 280 to 0.57922797 at y unit 101, and 345 to 0.5*(cos15+sin15) = 0.61237244 at y unit 103; exactly the six records are stored in insertion order and no off-grid angle reaches storage",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "service_placed_rotation_drives_collision_and_pick",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_service_placed_rotation_drives_collision_and_pick",
                "description": "Place a 45-degree yaw stone through the service hit path, probe voxel collision at the center, 0.49 and 0.56 along the rotated face normal and the bounding-box corner, then pick the rotated face from the free-cell corner",
            }
        ],
        "assertions": [
            {
                "id": "service_rotation_collision_pick",
                "description": "The service-placed rotation collides at its center and at 0.49 along the face normal but not at 0.56 or the bounding-box corner (the diamond |dx|+|dz| <= 0.70710678, within 1/16 of the exact face); the exact-OBB pick strikes at (sx+0.14644661, sy+1.5, sz+0.14644661) with outward normal (-0.70710678, 0, -0.70710678)",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "place_payload_codec_roundtrips_depth_and_rotation",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_place_payload_codec_roundtrips_depth_and_rotation",
                "description": "Encode and decode a PlaceBlockPayload carrying depth 0.125 and rotation (15,30,45) through a RegistryFriendlyByteBuf",
            }
        ],
        "assertions": [
            {
                "id": "place_payload_rotation_codec",
                "description": "The wire order depth (double) then rotation x/y/z (floats) roundtrips the whole record field for field",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "rotated_placement_roundtrips_through_chunk_nbt",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_rotated_placement_roundtrips_through_chunk_nbt",
                "description": "Place stone with rotation (15,30,45) and an identity-rotation control through the service hit path, write the chunk NBT and read it back through repeated reads and ProtoChunk-to-LevelChunk promotion",
            }
        ],
        "assertions": [
            {
                "id": "rotation_nbt_roundtrip",
                "description": "The rotated entry carries rotationX/Y/Z 15/30/45 and restores with the identical center, state and full transform through repeated reads and promotion; the identity entry omits all three rotation keys; both records share the hand-computed center (32,113,32), the identity control placed at depth 17/64, and restore in insertion order",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "rotated_placement_broadcasts_and_snapshot_carry_transform",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_rotated_placement_broadcasts_and_snapshot_carry_transform",
                "description": "Log in two real ServerPlayers with capturing connections, place a 45-degree yaw stone through the server ray entry, log in a fresh joiner after the placement exists, then break the placement",
            }
        ],
        "assertions": [
            {
                "id": "rotation_sync_consistent",
                "description": "The requester and the bystander each receive the BlockPlacedPayload carrying the full (15,30,45) transform at scale 1 for the hand-computed tilted center (32,113,32), the fresh joiner's chunk snapshot carries exactly the identical rotated record, and the break broadcast carries the same transform",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "item_placement_count_and_transform_survive_broadcast_and_snapshot",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_item_placement_count_and_transform_survive_broadcast_and_snapshot",
                "description": "Log in two real ServerPlayers with capturing connections, place a 5-apple stack with the normalized face-base-plus-wheel transform (285,135,0), then log in a fresh joiner after the placement exists",
            }
        ],
        "assertions": [
            {
                "id": "item_count_and_transform_sync_consistent",
                "description": "The placed record is an ItemPlacement with count 5 and the transform survives the server 1-degree snap unchanged; requester and bystander place broadcasts and the fresh joiner chunk snapshot each carry exactly that count-carrying record once",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "bottom_slab_on_support_top_places_half_height_box",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_bottom_slab_on_support_top_places_half_height_box",
                "description": "Place a creative oak slab through the service on a fractional (0.31,0.19) UP hit on the support top",
            }
        ],
        "assertions": [
            {
                "id": "bottom_slab_half_height_geometry",
                "description": "One record at the hand-computed 1/64 center (20,96,12) with SlabType.BOTTOM; the state-driven bounds span y [sy+1, sy+1.5] (half height); the vanilla grid stays unchanged",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "top_slab_against_lid_underside_places_mirrored_box",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_top_slab_against_lid_underside_places_mirrored_box",
                "description": "Replace the lid with stone, aim straight up from inside the free cell and place an oak slab through the server ray entry",
            }
        ],
        "assertions": [
            {
                "id": "top_slab_mirrored_geometry",
                "description": "The upward pick strikes the lid underside DOWN; one record at the cell center (32,96,32) with SlabType.TOP and bounds y [sy+1.5, sy+2]",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "full_block_places_flush_on_bottom_slab_top",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_full_block_places_flush_on_bottom_slab_top",
                "description": "Seed a bottom slab in the free cell, aim down from above its top and place stone through the server ray entry",
            }
        ],
        "assertions": [
            {
                "id": "flush_contact_on_slab_top",
                "description": "The placement pick beats the farther vanilla support hit; the stone anchor sits at sy+2.0 (units +128) and its bounds minY equals the slab top sy+1.5 exactly",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "bottom_slab_supports_standing_entity_at_half_height",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_bottom_slab_supports_standing_entity_at_half_height",
                "description": "Open the lid above a bottom slab, sweep a box down onto it and drop a real armor stand from one block above the slab top",
            }
        ],
        "assertions": [
            {
                "id": "half_height_standing",
                "description": "The fall clamps to (0,-0.1,0) at the slab top sy+1.5; strictly above the top is empty and the slab interior collides; the armor stand rests onGround at exactly sy+1.5",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "arrow_is_blocked_by_bottom_slab_collision_shape",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_arrow_is_blocked_by_bottom_slab_collision_shape",
                "description": "Drop a real arrow straight down from above an opened lid onto a bottom slab in the free cell",
            }
        ],
        "assertions": [
            {
                "id": "arrow_stops_at_slab_top",
                "description": "The arrow sticks (not pickable) resting at sy+1.55, blocked by the half-height slab top sy+1.5 instead of falling through to the support stone",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "downward_pick_strikes_bottom_slab_top_not_cell_top",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_downward_pick_strikes_bottom_slab_top_not_cell_top",
                "description": "Aim straight down at a bottom slab from eye height sy+1.9 and run the exact-OBB placement pick",
            }
        ],
        "assertions": [
            {
                "id": "exact_obb_pick_plane",
                "description": "The pick strikes the real slab top sy+1.5 (distance squared 0.16) with outward UP normal, not the anchor cell top sy+2",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "slab_pair_and_vanilla_block_coexist_and_break_selectively",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_slab_pair_and_vanilla_block_coexist_and_break_selectively",
                "description": "Put a vanilla stone in the free cell, service-place a bottom slab on the support top and a top slab against the stone lid underside, then creative-break from inside the bottom slab looking down",
            }
        ],
        "assertions": [
            {
                "id": "slab_coexistence_no_merge",
                "description": "Both slabs share the anchor (32,96,32) as two distinct records (no merge) beside the vanilla stone; the break removes only the bottom slab, leaving the top slab and the grid untouched",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "survival_slab_break_follows_vanilla_loot_rules",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_survival_slab_break_follows_vanilla_loot_rules",
                "description": "Survival-break five floating cobblestone slab targets (bottom with diamond pickaxe, bottom bare hand, double with pickaxe, silk-touch pickaxe, fortune-III pickaxe) after the vanilla hardness delays",
            }
        ],
        "assertions": [
            {
                "id": "vanilla_slab_loot",
                "description": "Bottom+pickaxe drops exactly 1 slab, double drops 2, silk touch drops the slab (not cobblestone), fortune III still drops 1, bare hand commits the break with 0 drops (correct-tool gate)",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "slab_records_roundtrip_through_chunk_nbt",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_slab_records_roundtrip_through_chunk_nbt",
                "description": "Service-place a bottom and a top oak slab sharing the cell center, write the chunk NBT and read it back through repeated reads and ProtoChunk-to-LevelChunk promotion",
            }
        ],
        "assertions": [
            {
                "id": "slab_nbt_roundtrip",
                "description": "Both entries name minecraft:oak_slab with Properties type bottom/top preserved; restored records equal the originals through repeated reads and promotion; the support stone survives",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "slab_state_id_roundtrips_through_placed_payload_codec",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_slab_state_id_roundtrips_through_placed_payload_codec",
                "description": "Encode and decode a BlockPlacedPayload carrying a SlabType.TOP state id through the real wire codec",
            }
        ],
        "assertions": [
            {
                "id": "slab_s2c_codec_roundtrip",
                "description": "The decoded payload equals the original and its state id maps back to the exact top slab state including SlabType.TOP",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "slab_placement_broadcasts_state_id_to_tracking_client",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_slab_placement_broadcasts_state_id_to_tracking_client",
                "description": "Log in a real ServerPlayer with a capturing connection and place an oak slab through the service hit path",
            }
        ],
        "assertions": [
            {
                "id": "slab_broadcast_state_id",
                "description": "The tracking client receives the real BlockPlacedPayload for the slab center whose state id resolves to SlabType.BOTTOM",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "ground_lantern_on_support_top_places_state_driven_box",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_ground_lantern_on_support_top_places_state_driven_box",
                "description": "Place a creative lantern through the service on an UP hit on the support top",
            }
        ],
        "assertions": [
            {
                "id": "ground_lantern_geometry",
                "description": "One record at the hand-computed cell center with the ground lantern state; the exact OBB spans y [sy+1, sy+1.5625] and x/z [0.3125, 0.6875] from the (5,0,5)-(11,9,11) collision bounds; the vanilla grid stays unchanged",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "hanging_lantern_against_stone_lid_places_top_flush_box",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_hanging_lantern_against_stone_lid_places_top_flush_box",
                "description": "Replace the lid with stone and place a creative lantern on a DOWN hit at the lid underside",
            }
        ],
        "assertions": [
            {
                "id": "hanging_lantern_geometry",
                "description": "One record at units y+120 with hanging=true; the exact OBB spans y [sy+1.4375, sy+2.0], top flush with the lid underside, from the (5,1,5)-(11,10,11) hanging collision bounds",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "oak_stairs_place_the_bounding_obb_of_their_l_shape",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_oak_stairs_place_the_bounding_obb_of_their_l_shape",
                "description": "Place creative oak stairs through the service on an UP hit on the support top",
            }
        ],
        "assertions": [
            {
                "id": "stairs_bounding_obb",
                "description": "The state is FACING=SOUTH, HALF=BOTTOM, SHAPE=STRAIGHT; both the exact OBB and the voxelized collision fill the whole anchor cell (ADR-0003 coarse bounding phase)",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "oak_fence_places_a_one_and_half_high_box",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_oak_fence_places_a_one_and_half_high_box",
                "description": "Place a creative oak fence through the service on an UP hit on the support top",
            }
        ],
        "assertions": [
            {
                "id": "fence_one_and_half_high_geometry",
                "description": "One record at the cell center with the standalone fence state; both the exact OBB and the voxelized collision span y [sy+1, sy+2.5] and x/z [0.375, 0.625], a half block beyond the anchor cell",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "floor_button_places_a_two_pixel_high_box",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_floor_button_places_a_two_pixel_high_box",
                "description": "Place a creative oak button through the service on an UP hit on the support top",
            }
        ],
        "assertions": [
            {
                "id": "floor_button_geometry",
                "description": "The state is FACE=FLOOR, FACING=SOUTH; the noCollission button falls back to its visual FLOOR_AABB_Z box: exact OBB and voxelized geometry span y [sy+1, sy+1.125], x [0.3125, 0.6875], z [0.375, 0.625], while physical and COLLIDER queries skip the record",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "floor_lever_places_a_state_driven_box",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_floor_lever_places_a_state_driven_box",
                "description": "Place a creative lever through the service on an UP hit on the support top",
            }
        ],
        "assertions": [
            {
                "id": "floor_lever_geometry",
                "description": "The state is FACE=FLOOR, FACING=SOUTH; the noCollission lever falls back to its visual UP_AABB_Z box: exact OBB and voxelized geometry span y [sy+1, sy+1.375], x [0.3125, 0.6875], z [0.25, 0.75], while physical and COLLIDER queries skip the record",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "fence_supports_standing_entity_at_one_and_half_height",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_fence_supports_standing_entity_at_one_and_half_height",
                "description": "Open the lid, store a fence at the cell center, sweep a box down onto it and drop a real armor stand from 1.0 above the fence top",
            }
        ],
        "assertions": [
            {
                "id": "fence_standing_height",
                "description": "The fall clamps to (0,-0.1,0) at the fence top sy+2.5, 0.05 above it is empty, the interior collides, and the armor stand rests onGround exactly at sy+2.5 like vanilla fence standing",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "fence_collision_and_suffocation_reach_beyond_the_anchor_cell",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_fence_collision_and_suffocation_reach_beyond_the_anchor_cell",
                "description": "Query collision with a box entirely inside the cell above the fence anchor and overlap a mock player's bounding box with the fence's upper half",
            }
        ],
        "assertions": [
            {
                "id": "fence_beyond_cell_query_and_suffocation",
                "description": "The above-anchor box collides and yields exactly the fence shape at its anchor pos reaching sy+2.5; the fence is not suffocating and the overlapping player registers no suffocation push-out",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "empty_collision_blocks_place_visual_only_records",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_empty_collision_blocks_place_visual_only_records",
                "description": "Place survival redstone wire, sapling, torch, button and lever through the original BlockItem state-resolution path on valid support",
            }
        ],
        "assertions": [
            {
                "id": "empty_collision_visual_only_records",
                "description": "Each item consumes exactly one source, retains a non-empty visual box and original state, is targetable, produces no physical or COLLIDER collision, writes only a placement record, and leaves the vanilla grid unchanged",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "invalid_original_support_rejects_without_consumption",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_invalid_original_support_rejects_without_consumption",
                "description": "Request a survival sapling placement on stone where the original BlockItem state cannot survive",
            }
        ],
        "assertions": [
            {
                "id": "invalid_original_support_rejected",
                "description": "Placement is rejected without consuming the source, writing a record, or changing the stone/air vanilla grid",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "standing_and_wall_items_use_their_original_wall_states",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_standing_and_wall_items_use_their_original_wall_states",
                "description": "Place survival torch and vine items against a valid north wall face",
            }
        ],
        "assertions": [
            {
                "id": "standing_wall_original_states",
                "description": "Torch resolves to WALL_TORCH and vine retains its wall-attached state; both are visual-only records and the vanilla wall/air grid stays unchanged",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "coral_plants_and_fans_resolve_in_water_without_world_writes",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_coral_plants_and_fans_resolve_in_water_without_world_writes",
                "description": "Place survival fire coral and fire coral fan in a vanilla water context on dirt",
            }
        ],
        "assertions": [
            {
                "id": "coral_waterlogged_states",
                "description": "Both records retain their original waterlogged states and visual-only collision behavior while the dirt/water vanilla grid stays unchanged",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "double_high_plant_derives_upper_and_keeps_vanilla_upper_rejection",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_double_high_plant_derives_upper_and_keeps_vanilla_upper_rejection",
                "description": "Place survival tall grass with a replaceable upper cell, then retry with stone in that cell",
            }
        ],
        "assertions": [
            {
                "id": "double_high_plant_second_part_and_upper_rejection",
                "description": "The valid record derives an UPPER second part without writing either vanilla cell; the blocked upper cell rejects placement without another record or source consumption",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "non_full_block_records_roundtrip_through_chunk_nbt",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_non_full_block_records_roundtrip_through_chunk_nbt",
                "description": "Place all six representatives (fence, ground lantern, stairs, floor button, floor lever on the support top; hanging lantern against the stone lid) coexisting in one cell, write the chunk through ChunkSerializer and read it back twice plus a LevelChunk promotion",
            }
        ],
        "assertions": [
            {
                "id": "non_full_block_nbt_roundtrip",
                "description": "All six records restore exactly at their two centers with state names oak_fence, lantern, oak_stairs, oak_button and lever; hanging=true survives at the lid center and hanging=false at the cell center; the support stone survives and the chunk is marked unsaved",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "non_full_block_state_ids_roundtrip_through_placed_payload_codec",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_non_full_block_state_ids_roundtrip_through_placed_payload_codec",
                "description": "Encode and decode BlockPlacedPayloads carrying all six representative state ids (ground and hanging lantern, wall button, top-half stairs, fence, floor lever) through the real wire codec",
            }
        ],
        "assertions": [
            {
                "id": "non_full_block_s2c_codec_roundtrip",
                "description": "Every decoded payload equals the original and its state id maps back to the exact state including hanging, face/facing and half/shape properties",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "wall_button_and_lever_place_state_driven_boxes",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_wall_button_and_lever_place_state_driven_boxes",
                "description": "Set stone in the shell cell south of the free cell and place a creative oak button and lever through the service on a NORTH-face hit",
            }
        ],
        "assertions": [
            {
                "id": "wall_button_lever_geometry",
                "description": "Both states are FACE=WALL, FACING=NORTH at the cell center; the visual-shape wall boxes span z [sz+0.875, sz+1.0] (button, y [sy+1.375, sy+1.625]) and z [sz+0.625, sz+1.0] (lever, y [sy+1.25, sy+1.75]), flush against the stone face; exactly two records and the free cell stays air",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "pointed_item_retrieval_is_atomic",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_pointed_item_retrieval_is_atomic",
                "description": "Store an apple x5 ItemPlacement above the support, log in a survival player whose ray strikes it, and retrieve one item at a time through the full drain, then probe a full inventory, a damaged pickaxe, a named stack, an off-ray declared center and a block-placement center",
            }
        ],
        "assertions": [
            {
                "id": "off_session_retrieval_is_atomic",
                "description": "Each retrieval returns the original record and moves exactly one item into the inventory while the remainder keeps count, center, transform, geometry and remembered marker; the final count-1 retrieval removes the record and leaves a remembered no-owner outline while the whole stack lands in the inventory; a full inventory refuses with the stored record and every slot unchanged; a damaged tool keeps its damage and a named stack keeps its custom name on both the inserted item and the remainder; a declared center off the ray-struck record and a block-placement center are both refused without touching storage or inventory",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "pointed_item_retrieval_supports_sneak_restock_and_half",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_pointed_item_retrieval_supports_sneak_restock_and_half",
                "description": "Use a pointed item placement while sneaking with a matching held stack, a full placement, a different held item, and a component-mismatched held stack",
            }
        ],
        "assertions": [
            {
                "id": "sneak_restock_and_half",
                "description": "Matching held items restock to 64 without changing geometry; otherwise sneaking use takes half, including full placements and component mismatches, while preserving held-stack counts",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "native_openable_blocks_preserve_transform_sync_and_actor_sound",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_native_openable_blocks_preserve_transform_sync_and_actor_sound",
                "description": "Toggle a transformed wooden door placement through the service with two connected players and capture actor sound and chunk synchronization",
            }
        ],
        "assertions": [
            {
                "id": "native_openable_state_sync_and_actor_sound",
                "description": "Both native toggles preserve center, transform and outline state, synchronize both halves to observers, and replay exactly one sound only to the actor",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "native_fence_gate_facing_and_iron_permissions",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_native_fence_gate_facing_and_iron_permissions",
                "description": "Open a fence gate from the native player-direction path and attempt hand interaction with iron door and trapdoor placements",
            }
        ],
        "assertions": [
            {
                "id": "native_gate_facing_and_iron_permissions",
                "description": "The fence gate preserves vanilla FACING behavior; iron placements remain unchanged and emit neither sound nor synchronization after rejection",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "native_trapdoor_isolates_ticks_and_coexisting_grid_block",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_native_trapdoor_isolates_ticks_and_coexisting_grid_block",
                "description": "Toggle a waterlogged wooden trapdoor placement co-located with a real stone grid block, then probe a non-openable placement",
            }
        ],
        "assertions": [
            {
                "id": "native_trapdoor_tick_and_grid_isolation",
                "description": "The native toggle changes only OPEN, retains WATERLOGGED, schedules no real fluid tick, and preserves the coexisting grid block and non-openable record",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "native_flower_pot_replaces_state_and_returns_flower",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_native_flower_pot_replaces_state_and_returns_flower",
                "description": "Insert poppies into a flower-pot placement in survival and creative, remove them with an empty hand, then try an invalid plant",
            }
        ],
        "assertions": [
            {
                "id": "native_flower_pot_state_and_item_return",
                "description": "Vanilla pot state replacement, survival consumption, creative retention, flower return and invalid-plant CONSUME semantics persist without touching the coexisting carpet; each commit emits one record to both clients",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "native_candle_empty_hand_extinguishes_without_dirtying_pass",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_native_candle_empty_hand_extinguishes_without_dirtying_pass",
                "description": "Extinguish a lit candle placement with an empty hand and use the unlit candle again",
            }
        ],
        "assertions": [
            {
                "id": "native_candle_extinguish_and_clean_pass",
                "description": "The first use stores LIT=false and replays one extinguish sound to each client; the second is a clean non-consuming PASS with no item, storage, sound or packet changes and the coexisting carpet survives",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "native_candle_merge_stacks_to_four_and_cap_consumes_nothing",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_native_candle_merge_stacks_to_four_and_cap_consumes_nothing",
                "description": "Merge three survival candle clicks into one placement and attempt a fifth candle at the vanilla cap",
            }
        ],
        "assertions": [
            {
                "id": "native_candle_merge_and_cap",
                "description": "CANDLES advances from one to four while exact center, transform and coexisting carpet survive, survival consumes three source items, each merge emits one record and place sound, and the cap returns non-consuming FAIL without side effects",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "native_rotated_slab_merge_uses_local_hit_face",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_native_rotated_slab_merge_uses_local_hit_face",
                "description": "Place a lid-top bottom slab rotated 90 degrees around X, then merge another slab through its world SOUTH/local UP face",
            }
        ],
        "assertions": [
            {
                "id": "native_rotated_slab_local_hit",
                "description": "The inverse-transformed local UP hit produces a double slab while preserving center, transform, source consumption and the coexisting carpet; observers receive one record and one bystander place sound for the merge",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "native_evolved_outline_restore_conserves_resources",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_native_evolved_outline_restore_conserves_resources",
                "description": "Evolve slab, candle and sea-pickle placements through native interactions, break and restore each from one matching item, then break again; also reject a potted flowerpot restore from an empty pot",
            }
        ],
        "assertions": [
            {
                "id": "native_evolved_restore_resource_conservation",
                "description": "Evolved breaks drop the real double-slab, four-candle, four-sea-pickle and potted-pot loot; restores derive fresh source-item state, consume exactly one item, preserve pose and synchronize outline removal; repeated breaks drop only one restored unit, while potted-pot rejection preserves the item and outline",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "banner_patterns_survive_place_transform_storage_and_wire",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_banner_patterns_survive_place_transform_storage_and_wire",
                "description": "Place a survival black banner carrying three BANNER_PATTERNS layers through the service on the support top face, rebuild its pose and state, then roundtrip the chunk through ChunkSerializer and the record through the PlacementPlacedPayload wire codec",
            }
        ],
        "assertions": [
            {
                "id": "banner_content_roundtrips",
                "description": "The banner is admitted with ROTATION=8 at the hand-computed cell center and consumes one source; the captured snapshot restores a level-bound BannerBlockEntity whose patterns equal the item's layers after withPose, withState, chunk NBT reload and wire decode; the NBT entry carries a blockEntity compound with patterns; mutating the exposed snapshot tag leaves the stored record unchanged",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "chest_contents_survive_place_transform_storage_wire_and_malicious_restore",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_chest_contents_survive_place_transform_storage_wire_and_malicious_restore",
                "description": "Place a survival chest carrying CONTAINER contents through the service, restore it at the derived pos, forge snapshot id/pos metadata, rebuild the pose, and roundtrip chunk NBT and the placed payload wire",
            }
        ],
        "assertions": [
            {
                "id": "chest_content_and_restore_authority",
                "description": "The chest is admitted FACING NORTH SINGLE at the cell center; the synthetic restore is a ChestBlockEntity bound to the server level whose registryAccess re-save restores the same contents; a forged minecraft:command_block id and far-away x/y/z change neither the restored type nor its position; contents survive withPose, chunk reload and wire decode; the exposed snapshot is a defensive copy",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "survival_break_loot_returns_banner_patterns_and_container_contents_once",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_survival_break_loot_returns_banner_patterns_and_container_contents_once",
                "description": "Place a patterned banner, a filled chest and a filled shulker box coexisting in one cell through the service, then break each with a grounded bare-hand survival player after the vanilla hardness delay",
            }
        ],
        "assertions": [
            {
                "id": "loot_content_drops_exactly_once",
                "description": "Each break commits its record and the banner break leaves its remembered outline; the banner drops exactly once with its BANNER_PATTERNS intact; the chest drops one chest item without a CONTAINER component plus each content stack exactly once; the shulker drops only one shulker item whose CONTAINER equals the stored contents with no loose scatter; every spawned ItemEntity is discarded",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "restore_recaptures_new_source_and_drops_old_snapshot",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_restore_recaptures_new_source_and_drops_old_snapshot",
                "description": "Break a placed chest carrying old contents, then restore its remembered outline through both restoredRecord overloads with a new chest carrying different contents, a plain chest and a mismatched furnace",
            }
        ],
        "assertions": [
            {
                "id": "restore_uses_new_source_only",
                "description": "The old contents drop exactly once; the server overload returns the outline's center, transform and marker with a snapshot recaptured from the new source (new contents restore, old absent), the pure overload returns no snapshot, a plain chest recaptures an empty container, a mismatched source is rejected by both overloads, and the outline keeps its old snapshot untouched without a storage write",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
    {
        "id": "no_snapshot_model_record_keeps_legacy_binary_and_behavior",
        "structure": "placefree:basic_block_placement",
        "steps": [
            {
                "id": "execute_no_snapshot_model_record_keeps_legacy_binary_and_behavior",
                "description": "Place a survival stone through the service, inspect its chunk NBT entry, roundtrip chunk and wire, then break it with a diamond pickaxe after the vanilla delay",
            }
        ],
        "assertions": [
            {
                "id": "model_record_regression_unchanged",
                "description": "The stone record carries no snapshot, its NBT entry has no blockEntity key, chunk and wire roundtrips stay equal with null blockEntityData, restore returns null, and the survival break drops exactly one cobblestone",
            }
        ],
        "visual_checks": headless_visual_checks(),
    },
]


CLIENT_WORLD_ID = "placefree_ai_smoke"
CLIENT_WORLD_SEED = 0

# Real-client smoke: one end-to-end item, no visual inspection. The client must
# prove it reached the dedicated world, not merely that a window started.
EXPECTED_CLIENT_TESTS = [
    {
        "id": "singleplayer_block_placement_synchronized",
        "steps": [
            {
                "id": "initialize_fixed_seed_world",
                "description": "Start the test-only dedicated server headless and generate the fixed-seed client world",
            },
            {
                "id": "quickplay_enter_world",
                "description": "Launch the real client with --quickPlaySingleplayer for the dedicated test world",
            },
            {
                "id": "prepare_placement_scene",
                "description": "Let the integrated server set a stone support and teleport the creative player into aim range",
            },
            {
                "id": "probe_non_alt_gate",
                "description": "Call the client placement entry without Alt and verify that nothing is sent or stored",
            },
            {
                "id": "send_alt_placement",
                "description": "Call the same client entry with Alt and let the C2S request run the normal server placement path",
            },
            {
                "id": "confirm_network_sync",
                "description": "Read the server and client chunk storage and compare the synchronized record",
            },
            {
                "id": "probe_non_alt_right_gate",
                "description": "After the placement synchronized, call the client placement entry without Alt again and verify nothing is sent, stored or dropped",
            },
            {
                "id": "send_break_request",
                "description": "Call the real client attack gate so a BreakBlockPayload START travels the normal C2S path",
            },
            {
                "id": "confirm_break_sync",
                "description": "Read both chunk storages and the drop area until the pointed record is removed on both sides with no item drop",
            },
            {
                "id": "place_again_after_break",
                "description": "After the break verified, send the same Alt placement request again at the unchanged aim",
            },
            {
                "id": "teleport_out_of_view",
                "description": "Teleport the server player 512 blocks away so the support chunk leaves the client view distance",
            },
            {
                "id": "wait_chunk_unload",
                "description": "With the spawn-chunk radius disabled, poll both chunk sources until the support chunk is unloaded on the client AND the server, then dwell so the save completes",
            },
            {
                "id": "teleport_back",
                "description": "Teleport the player back to the exact original pose so the chunk reloads from its saved NBT",
            },
            {
                "id": "confirm_reload_snapshot",
                "description": "Probe until both storages hold the reloaded record again and the client received it through the chunk snapshot S2C payload",
            },
            {
                "id": "exit_and_save_world",
                "description": "Disconnect to the title screen; the integrated server saves the world and fully shuts down before the scenario continues",
            },
            {
                "id": "reenter_saved_world",
                "description": "Re-open the same save through the world-open flow and wait for the client scene to be ready again",
            },
            {
                "id": "confirm_reentry_snapshot",
                "description": "Probe until both storages hold the record again after the full world save and load, with the client restored through the chunk snapshot S2C payload",
            },
            {
                "id": "aim_reloaded_placement_face",
                "description": "Aim the client externally at the reloaded furnace's south face from the original standing pose",
            },
            {
                "id": "place_against_reloaded_face",
                "description": "Alt-place a second furnace against the reloaded placement's face through the normal C2S request path",
            },
            {
                "id": "confirm_face_adjacency",
                "description": "Probe both storages until the new record sits one block along the aimed face normal with the original record, support and vanilla grid cell intact",
            },
            {
                "id": "reaim_for_reloaded_break",
                "description": "Move above the original furnace and look straight down so the adjacent face record cannot shadow the break aim",
            },
            {
                "id": "break_reloaded_placement",
                "description": "Reuse the real client attack gate to break the reloaded placement and verify removal on both sides",
            },
            {
                "id": "walk_into_placement_face",
                "description": "Add a unit placement whose -x face sits at x=2.25 off the integer grid, walk the real client player into it for 30 ticks and read the final position",
            },
        ],
        "assertions": [
            {
                "id": "non_alt_preserved",
                "description": "Without Alt the client sends no request and neither side stores a record",
            },
            {
                "id": "server_recorded",
                "description": "The Alt request makes the server store exactly one new record",
            },
            {
                "id": "client_synchronized",
                "description": "The client receives the same center and state through the S2C payload",
            },
            {
                "id": "default_orientation",
                "description": "The recorded furnace keeps the vanilla orientation resolved from the player's rotation",
            },
            {
                "id": "original_grid_unchanged",
                "description": "The cell that vanilla placement would have filled and the stone support are unchanged",
            },
            {
                "id": "non_alt_right_preserved",
                "description": "After placement, a right click without Alt sends no request and keeps the record, the client mirror and the drop count unchanged",
            },
            {
                "id": "break_removed",
                "description": "The break request removes exactly the pointed record on the server while every baseline record, the stone support and the vanilla grid cell stay",
            },
            {
                "id": "creative_break_no_drop",
                "description": "Breaking the furnace placement in creative mode spawns no item drop",
            },
            {
                "id": "client_break_synchronized",
                "description": "The client removes the same record through the S2C payload and keeps its baseline count",
            },
            {
                "id": "support_unchanged",
                "description": "The stone support block is still stone after the break",
            },
            {
                "id": "reload_record_persisted",
                "description": "The server chunk storage keeps the placed record through a real chunk unload and reload and through a full world exit and re-entry",
            },
            {
                "id": "reload_snapshot_synchronized",
                "description": "After the chunk reloads and after world re-entry, the client storage receives the identical center and state through the chunk snapshot S2C payload",
            },
            {
                "id": "reload_face_server_adjacent",
                "description": "Against the reloaded placement's face the server stores exactly one new furnace one block along the aimed face normal while the reloaded record, stone support and vanilla grid cell stay",
            },
            {
                "id": "reload_face_client_adjacent",
                "description": "The client receives the same adjacent center and state through the S2C payload and keeps the reloaded record",
            },
            {
                "id": "flush_walk_stays_solid",
                "description": "After 30 walk ticks the player is held flush at x=1.95 (face 2.25 minus half width 0.3): no backward push-away drift and no pass-through",
            },
        ],
        "visual_checks": [
            {
                "id": "client_visuals",
                "status": "not_applicable",
                "reason": "Real-client smoke has no visual inspection items",
            }
        ],
    },
]


DEFAULT_VISUAL_DWELL_SECONDS = 3.0
VISUAL_PHASE = "visual_hold"
VISUAL_ACTIONS = ["break_placement", "turn_right_1", "turn_right_2"]
VISUAL_TEST_ID = "real_client_visual_sequence_completed"
VISUAL_FEEDBACK_UNAVAILABLE = (
    "visual feedback unavailable (interactive user response required)"
)
VISUAL_SUPERSEDED_SAME_PACE = "superseded by user-requested same-pace rerun"
VISUAL_SUPERSEDED_SLOWER = "superseded by user-requested slower rerun"

# Visual handoff: one automatic sequence with four user-observed checkpoints.
# Only the interactive feedback collector may move a check beyond pending.
EXPECTED_VISUAL_TESTS = [
    {
        "id": VISUAL_TEST_ID,
        "steps": [
            {
                "id": "initialize_fixed_seed_world",
                "description": "Start the test-only dedicated server headless and generate the fixed-seed client world",
            },
            {
                "id": "quickplay_enter_world",
                "description": "Launch the real client with --quickPlaySingleplayer for the dedicated test world",
            },
            {
                "id": "break_placement_after_initial_dwell",
                "description": "After the initial dwell shows the complete furnace, send a real break request and dwell on the result",
            },
            {
                "id": "paced_right_turns",
                "description": "Turn the view right by 90 degrees twice, pausing the configured dwell before each turn",
            },
            {
                "id": "hold_final_scene_until_window_close",
                "description": "Keep the final scene on screen until the user closes the window",
            },
        ],
        "assertions": [
            {
                "id": "visual_handoff_sequence_completed",
                "description": "The client loaded the dedicated world, sent the break and both turns, and reached the visual hold",
            }
        ],
        "visual_checks": [
            {
                "id": "initial_world_view",
                "status": "not_executed",
                "description": "The first dwell shows the real game world, not the main menu, a loading screen, a black screen or a broken frame, with one complete furnace placement before the break: its front faces the player, the whole block sits outside the supporting stone face, and there are no missing faces, flickering or black blocks",
                "note": None,
                "feedback_source": None,
            },
            {
                "id": "break_result_visible",
                "status": "not_executed",
                "description": "After the break action and its dwell the furnace placement is gone, the stone support and platform remain, and exactly one furnace item drop is visible",
                "note": None,
                "feedback_source": None,
            },
            {
                "id": "first_turn_visible",
                "status": "not_executed",
                "description": "One 90-degree turn to the right happens after the break-result dwell",
                "note": None,
                "feedback_source": None,
            },
            {
                "id": "second_turn_visible",
                "status": "not_executed",
                "description": "A second 90-degree turn to the right happens after the next dwell",
                "note": None,
                "feedback_source": None,
            },
            {
                "id": "final_view_held",
                "status": "not_executed",
                "description": "After the second turn and last dwell no automatic view change happens; the final scene stays until the user closes the window",
                "note": None,
                "feedback_source": None,
            },
        ],
    },
]


def visual_dwell_ticks(seconds):
    """Client ticks for a dwell; one second is twenty ticks at the fixed tick rate."""
    return max(1, round(seconds * 20))


def gradle_run_cmd(task, run_id, run_dir):
    """Bounded Gradle invocation; --no-daemon keeps every child inside this run's session."""
    return [
        "./gradlew",
        "--no-daemon",
        task,
        f"-PaiTestRunId={run_id}",
        f"-PaiTestRunDir={run_dir}",
    ]


def gradle_java_home():
    """Reuse Gradle's own configured JVM when no java is on PATH (WSL toolchain setup)."""
    for props in (REPO_ROOT / "gradle.properties", pathlib.Path.home() / ".gradle" / "gradle.properties"):
        try:
            lines = props.read_text(encoding="utf-8").splitlines()
        except OSError:
            continue
        for line in lines:
            if line.startswith("org.gradle.java.home="):
                home = pathlib.Path(line.split("=", 1)[1].strip()).expanduser()
                if (home / "bin" / "java").is_file():
                    return str(home)
    return None


def child_env(headless=True):
    """Environment for a game process; windowed stages inherit the display."""
    env = dict(os.environ)
    # NeoForge userdev misbehaves with CI set.
    env.pop("CI", None)
    # Headless stages must not open a window; the real client needs the display.
    if headless:
        for var in ("DISPLAY", "WAYLAND_DISPLAY"):
            env.pop(var, None)
    if shutil.which("java") is None and not env.get("JAVA_HOME"):
        home = gradle_java_home()
        if home:
            env["JAVA_HOME"] = home
    return env


def proc_fields(pid):
    """Return (state, ppid, pgid) from /proc/<pid>/stat, or None when unavailable."""
    try:
        text = pathlib.Path(f"/proc/{pid}/stat").read_text(encoding="utf-8")
    except OSError:
        return None
    # comm may contain spaces or parentheses; fields resume after the last ')'.
    fields = text.rsplit(")", 1)[1].split()
    if len(fields) < 3:
        return None
    return fields[0], int(fields[1]), int(fields[2])


def process_stat(pid):
    """Return {pid, ppid, pgid} from /proc/<pid>/stat, or None when unavailable."""
    fields = proc_fields(pid)
    if fields is None:
        return None
    _, ppid, pgid = fields
    return {"pid": pid, "ppid": ppid, "pgid": pgid}


def process_state(pid):
    """Return the /proc state letter ('R', 'S', 'Z', ...) or None when unavailable."""
    fields = proc_fields(pid)
    return None if fields is None else fields[0]


def owned_group_members(pgid):
    """Snapshot of the processes that belong to this run's owned process group only."""
    members = []
    if pgid is None:
        return members
    try:
        entries = list(pathlib.Path("/proc").iterdir())
    except OSError:
        return members
    for entry in entries:
        if not entry.name.isdigit():
            continue
        info = process_stat(int(entry.name))
        if info is not None and info["pgid"] == pgid:
            members.append(info)
    members.sort(key=lambda member: member["pid"])
    return members


def group_has_live_members(pgid):
    """True when a non-zombie process still belongs to this owned group."""
    if pgid is None:
        return False
    try:
        entries = list(pathlib.Path("/proc").iterdir())
    except OSError:
        return False
    for entry in entries:
        if not entry.name.isdigit():
            continue
        fields = proc_fields(int(entry.name))
        if fields is not None and fields[2] == pgid and fields[0] != "Z":
            return True
    return False


# Gradle fails its run task with exit 1 when the launched game exits non-zero; the
# game's own code is in this message and is the process exit a result must record.
GRADLE_GAME_EXIT = re.compile(r"finished with non-zero exit value (\d+)")


def reported_exit_code(exit_code, log_path):
    """Recover the game exit code that Gradle hid behind its own build failure."""
    if exit_code is None or exit_code == 0:
        return exit_code
    try:
        text = log_path.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return exit_code
    matches = GRADLE_GAME_EXIT.findall(text)
    return int(matches[-1]) if matches else exit_code


def pump_stdout(proc, log, lock, quiet, eof):
    """Stream the child's merged output into console.log until EOF."""
    try:
        for line in proc.stdout:
            if not quiet:
                sys.stdout.write(line)
                sys.stdout.flush()
            with lock:
                log.write(line)
                log.flush()
    except (OSError, ValueError):
        pass
    finally:
        eof.set()


def new_run_dir():
    stamp = datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%S.%fZ")
    run_id = f"{stamp}-{uuid.uuid4().hex}"
    run_dir = RUNS_DIR / run_id
    try:
        run_dir.mkdir(parents=True, exist_ok=False)
    except FileExistsError:
        print(f"run directory already exists, refusing to reuse: {run_dir}", file=sys.stderr)
        sys.exit(1)
    return run_id, run_dir


def new_tests(manifest=EXPECTED_TESTS):
    """Deep-copy a manifest so nested per-run state never leaks across runs."""
    tests = copy.deepcopy(manifest)
    for test in tests:
        test["status"] = "not_executed"
        test["failure_reason"] = None
        for assertion in test["assertions"]:
            assertion["status"] = "not_executed"
            assertion["failure_reason"] = None
    return tests


def collect_tests(run_dir, run_id):
    """Reconcile gametest.xml and completion.json against the manifest.

    Returns (tests, error). Unreadable, incomplete or conflicting artifacts are
    infrastructure errors; reliably parsed per-test outcomes are kept as-is and
    missing items stay not_executed rather than masquerading as behavior failures.
    """
    tests = new_tests()
    xml_path = run_dir / "gametest.xml"
    try:
        root = ET.parse(xml_path).getroot()
    except FileNotFoundError:
        return tests, "gametest.xml missing: the game produced no test report"
    except ET.ParseError as exc:
        return tests, f"gametest.xml unparseable: {exc}"

    expected_ids = {test["id"] for test in tests}
    cases = {}
    for case in root.iter("testcase"):
        name = case.get("name")
        if name in cases:
            return tests, f"gametest.xml incomplete: duplicate testcase {name}"
        if name not in expected_ids:
            return tests, f"gametest.xml incomplete: unexpected testcase {name}"
        cases[name] = case

    missing = []
    for test in tests:
        case = cases.get(test["id"])
        if case is None:
            missing.append(test["id"])
            continue
        if case.get("classname") != test["structure"]:
            return tests, (
                f"gametest.xml incomplete: testcase {test['id']} classname "
                f"{case.get('classname')!r} does not match {test['structure']!r}"
            )
        failure = case.find("failure")
        skipped = case.find("skipped")
        assertion = test["assertions"][0]
        if failure is not None:
            reason = (
                failure.get("message")
                or (failure.text or "").strip()
                or "GameTest reported a failure without diagnostic detail"
            )
            test["status"] = "behavior_failed"
            test["failure_reason"] = reason
            assertion["status"] = "behavior_failed"
            assertion["failure_reason"] = reason
        elif skipped is not None:
            reason = skipped.get("message") or (skipped.text or "").strip() or None
            test["status"] = "not_executed"
            test["failure_reason"] = reason
            assertion["status"] = "not_executed"
            assertion["failure_reason"] = reason
        else:
            test["status"] = "passed"
            assertion["status"] = "passed"
    if missing:
        return tests, "gametest.xml incomplete: expected testcase(s) missing: " + ", ".join(missing)

    marker_path = run_dir / "completion.json"
    try:
        marker_text = marker_path.read_text(encoding="utf-8")
    except FileNotFoundError:
        return tests, "completion.json missing: the game produced no completion marker"
    except OSError as exc:
        return tests, f"completion.json invalid: unreadable: {exc}"
    try:
        marker = json.loads(marker_text)
    except ValueError as exc:
        return tests, f"completion.json invalid: unparseable: {exc}"
    if not isinstance(marker, dict):
        return tests, "completion.json invalid: marker is not a JSON object"
    if marker.get("run_id") != run_id:
        return tests, f"completion.json invalid: run_id {marker.get('run_id')!r} does not match {run_id!r}"
    if marker.get("complete") is not True:
        return tests, "completion.json invalid: complete is not true"
    marker_tests = marker.get("tests")
    if not isinstance(marker_tests, dict):
        return tests, "completion.json invalid: tests is not a JSON object"
    if set(marker_tests) != expected_ids:
        return tests, "completion.json invalid: test ID set does not match the manifest"
    for test in tests:
        if marker_tests[test["id"]] != test["status"]:
            return tests, (
                f"completion.json invalid: {test['id']} marker status {marker_tests[test['id']]!r} "
                f"does not match XML status {test['status']!r}"
            )
    return tests, None


def classify_result(exit_code, tests, error):
    """Overall verdict in fixed priority order.

    Collection errors and infrastructure failures outrank everything; a real
    behavior failure stands even when the process exited 0; a non-zero exit
    without a behavior-failure report is an infrastructure failure; visual
    failures and unconfirmed work follow; only an all-green run passes.
    """
    if error is not None:
        return "infrastructure_failed", error
    infra = [t for t in tests if t["status"] == "infrastructure_failed"]
    if infra:
        detail = "; ".join(f"{t['id']}: {t['failure_reason']}" for t in infra)
        return "infrastructure_failed", f"infrastructure_failed test(s): {detail}"
    failed = [t["id"] for t in tests if t["status"] == "behavior_failed"]
    if failed:
        return "behavior_failed", "behavior_failed test(s): " + ", ".join(failed)
    if exit_code is not None and exit_code != 0:
        return "infrastructure_failed", (
            f"result/exit conflict or abnormal exit: process exited {exit_code} without a behavior-failure report"
        )
    visual = [(t["id"], v) for t in tests for v in t["visual_checks"]]
    visual_failed = [f"{tid}/{v['id']}" for tid, v in visual if v["status"] == "failed"]
    if visual_failed:
        return "behavior_failed", "visual check(s) failed: " + ", ".join(visual_failed)
    unconfirmed = [t["id"] for t in tests if t["status"] == "not_executed"]
    unconfirmed += [
        f"{tid}/{v['id']}"
        for tid, v in visual
        if v["status"] in ("pending", "uncertain", "not_observed", "not_executed")
    ]
    if unconfirmed:
        return "not_executed", "not executed or unconfirmed: " + ", ".join(unconfirmed)
    if all(t["status"] == "passed" for t in tests) and all(
        v["status"] in ("passed", "not_applicable") for _, v in visual
    ):
        return "passed", None
    return "infrastructure_failed", "unrecognized result state"


def write_result(
    run_dir,
    run_id,
    exit_code,
    tests,
    error,
    fault_injection=None,
    timeout_seconds=None,
    process_tree=None,
    junit_xml="gametest.xml",
    world_initialization=None,
    failure_reason=None,
    visual_handoff=None,
):
    status, classified_reason = classify_result(exit_code, tests, error)
    result = {
        "run_id": run_id,
        "status": status,
        "failure_reason": failure_reason if failure_reason is not None else classified_reason,
        "exit_code": exit_code,
        "fault_injection": fault_injection,
        "timeout_seconds": timeout_seconds,
        "process_tree": process_tree,
        "raw_log": "console.log",
        "junit_xml": junit_xml,
        "completion_marker": "completion.json",
    }
    if world_initialization is not None:
        result["world_initialization"] = world_initialization
    if visual_handoff is not None:
        result["visual_handoff"] = visual_handoff
    result["tests"] = tests
    result_path = run_dir / "result.json"
    result_path.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    return result, result_path


def finish_not_started(
    run_dir, run_id, tests, error, *, quiet, timeout_seconds, log_path, visual_handoff=None
):
    """Record a world-preparation failure without claiming any test artifact exists."""
    log_path.write_text(f"AI_TEST_NOT_STARTED: {error}\n", encoding="utf-8")
    return finish_run(
        run_dir,
        run_id,
        None,
        tests,
        error,
        quiet=quiet,
        timeout_seconds=timeout_seconds,
        log_path=log_path,
        junit_xml=None,
        visual_handoff=visual_handoff,
    )


def summarize_items(tests, key):
    """Aggregate one manifest item list across tests for the quiet summary.

    failed_ids keeps manifest order and collects behavior failures from automatic
    assertions and explicit failures from human visual checks.
    """
    items = [item for test in tests for item in test[key]]
    return {
        "total": len(items),
        "passed": sum(1 for item in items if item["status"] == "passed"),
        "pending": sum(1 for item in items if item["status"] == "pending"),
        "failed_ids": [
            item["id"] for item in items if item["status"] in {"failed", "behavior_failed"}
        ],
    }


def finish_run(
    run_dir,
    run_id,
    exit_code,
    tests,
    error,
    *,
    quiet,
    timeout_seconds,
    log_path,
    fault_injection=None,
    process_tree=None,
    junit_xml="gametest.xml",
    world_initialization=None,
    failure_reason=None,
    visual_handoff=None,
):
    """Write result.json, print the run summary, and return the process exit code."""
    result, result_path = write_result(
        run_dir,
        run_id,
        exit_code,
        tests,
        error,
        fault_injection=fault_injection,
        timeout_seconds=timeout_seconds,
        process_tree=process_tree,
        junit_xml=junit_xml,
        world_initialization=world_initialization,
        failure_reason=failure_reason,
        visual_handoff=visual_handoff,
    )
    if quiet:
        summary = {
            "run_id": run_id,
            "status": result["status"],
            "failure_reason": result["failure_reason"],
            "exit_code": exit_code,
            "fault_injection": fault_injection,
            "timeout_seconds": timeout_seconds,
            "assertions": summarize_items(tests, "assertions"),
            "visual_checks": summarize_items(tests, "visual_checks"),
            "result": str(result_path),
            "log": str(log_path),
        }
        if world_initialization is not None:
            summary["world_initialization"] = world_initialization
        print("AI_TEST_RESULT " + json.dumps(summary, separators=(",", ":")))
    else:
        print(f"run_id: {run_id}")
        print(f"result: {result_path}")
        print(f"log:    {log_path}")
    return 0 if result["status"] == "passed" else 1


def apply_artifact_injection(run_dir, mode):
    """Corrupt collected artifacts after the process ends, before collection.

    Game-side modes (assertion-failure, abnormal-exit, timeout, exit-conflict) need
    no artifact changes; their distortion happens inside the real GameTest run. Any
    failure here must surface as an infrastructure error.
    """
    if mode == "missing-result":
        (run_dir / "gametest.xml").unlink()
    elif mode == "incomplete-result":
        xml_path = run_dir / "gametest.xml"
        tree = ET.parse(xml_path)
        expected_ids = {test["id"] for test in EXPECTED_TESTS}
        for suite in tree.getroot().iter("testsuite"):
            for case in list(suite):
                if case.tag == "testcase" and case.get("name") in expected_ids:
                    suite.remove(case)
        tree.write(xml_path, encoding="utf-8", xml_declaration=True)
    elif mode == "missing-completion":
        (run_dir / "completion.json").unlink()


def run_owned_process(
    cmd,
    log_path,
    quiet,
    timeout_seconds,
    shutdown_grace_seconds,
    headless,
    release_deadline_when=None,
):
    """Run cmd as the root of its own session under one deadline; clean only that tree.

    Returns (exit_code, error, process_tree). The tree schema is fixed at
    root_pid/pgid/members_before_cleanup/term_sent/kill_sent. A deadline breach
    becomes a timeout error after SIGTERM, a bounded grace period and SIGKILL,
    aimed only at this run's owned process group (never matched by process name).

    With release_deadline_when (a no-arg predicate) the timeout only bounds the
    phase before the predicate turns true. Afterwards the root may run until the
    user closes it; once the root exits, the pipe must reach EOF within the
    shutdown grace period, so an escaped descendant holding the pipe can never
    hang the controller. That stall is reported like a process leak.
    """
    process_tree = {
        "root_pid": None,
        "pgid": None,
        "members_before_cleanup": [],
        "term_sent": False,
        "kill_sent": False,
    }
    exit_code = 1
    error = None
    log_lock = threading.Lock()
    with open(log_path, "w", encoding="utf-8", errors="replace") as log:

        def write_log(text):
            with log_lock:
                log.write(text)
                log.flush()

        try:
            proc = subprocess.Popen(
                cmd,
                cwd=REPO_ROOT,
                env=child_env(headless=headless),
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                encoding="utf-8",
                errors="replace",
                bufsize=1,
                start_new_session=True,
            )
        except OSError as exc:
            message = f"failed to launch {cmd[0]}: {exc}"
            write_log(message + "\n")
            if not quiet:
                print(message, file=sys.stderr)
            error = message
        else:
            root_pid = proc.pid
            pgid = proc.pid
            process_tree["root_pid"] = root_pid
            process_tree["pgid"] = pgid
            eof = threading.Event()
            reader = threading.Thread(
                target=pump_stdout, args=(proc, log, log_lock, quiet, eof), daemon=True
            )
            reader.start()
            deadline = time.monotonic() + timeout_seconds
            released = False
            root_exit_code = None
            timed_out = False
            exit_grace_deadline = None
            output_stalled = False

            def reap_root():
                nonlocal root_exit_code
                if root_exit_code is None and proc.poll() is not None:
                    root_exit_code = proc.wait()

            def close_stdout():
                try:
                    proc.stdout.close()
                except (OSError, ValueError):
                    pass

            # Wait for both root exit and stdout EOF. A descendant holding the pipe
            # cannot bypass the deadline by keeping the reader blocked. After the
            # hold predicate releases the deadline, only the post-exit pipe grace
            # remains bounded.
            while True:
                reap_root()
                if root_exit_code is not None and eof.is_set():
                    break
                if not released:
                    if release_deadline_when is not None and release_deadline_when():
                        released = True
                        deadline = None
                if not released:
                    if time.monotonic() >= deadline:
                        timed_out = True
                        break
                elif root_exit_code is not None:
                    if exit_grace_deadline is None:
                        exit_grace_deadline = (
                            time.monotonic() + shutdown_grace_seconds
                        )
                    elif time.monotonic() >= exit_grace_deadline:
                        output_stalled = True
                        break
                eof.wait(POLL_INTERVAL_SECONDS)
            if timed_out:
                error = f"timeout after {timeout_seconds} seconds"
            elif output_stalled:
                error = (
                    f"client output did not close within {shutdown_grace_seconds} "
                    "seconds after the root process exited"
                )
            elif group_has_live_members(pgid):
                # The root is gone but descendants in its owned group are still alive.
                error = "owned process tree still running after root process exited"
            if error is not None:
                prefix = "AI_TEST_TIMEOUT" if timed_out else "AI_TEST_PROCESS_LEAK"
                process_tree["members_before_cleanup"] = owned_group_members(pgid)
                write_log(f"{prefix}: {error}; owned pgid={pgid}; sending SIGTERM\n")
                try:
                    os.killpg(pgid, signal.SIGTERM)
                except ProcessLookupError:
                    write_log(f"{prefix}: owned process group already exited\n")
                else:
                    process_tree["term_sent"] = True
                    write_log(f"{prefix}: sent SIGTERM to owned process group\n")
                grace_deadline = time.monotonic() + shutdown_grace_seconds
                while time.monotonic() < grace_deadline:
                    reap_root()
                    if not group_has_live_members(pgid):
                        break
                    time.sleep(POLL_INTERVAL_SECONDS)
                if group_has_live_members(pgid):
                    try:
                        os.killpg(pgid, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                    else:
                        process_tree["kill_sent"] = True
                        write_log(f"{prefix}: sent SIGKILL to owned process group\n")
                if root_exit_code is None:
                    try:
                        root_exit_code = proc.wait(timeout=shutdown_grace_seconds)
                    except subprocess.TimeoutExpired:
                        write_log(f"{prefix}: root process did not exit after cleanup\n")
                        root_exit_code = -1
                exit_code = root_exit_code
                # Never close a pipe while the reader may be blocked in readline():
                # CPython's close() waits on the same buffer lock, which can hang
                # forever if an escaped descendant still holds the write end.
                reader.join(timeout=1.0)
                if not reader.is_alive():
                    close_stdout()
            else:
                exit_code = root_exit_code
                reader.join()
                close_stdout()
    return exit_code, error, process_tree


def run_gametest(
    inject=None,
    quiet=False,
    timeout_seconds=DEFAULT_TIMEOUT_SECONDS,
    shutdown_grace_seconds=DEFAULT_SHUTDOWN_GRACE_SECONDS,
):
    run_id, run_dir = new_run_dir()
    game_dir = run_dir / "game"
    structures_dir = game_dir / "gameteststructures"
    log_path = run_dir / "console.log"
    try:
        structures_dir.mkdir(parents=True)
        # The 1.21.1 dev SNBT loader reads gameteststructures/ relative to the process
        # working directory (StructureTemplateManager.loadFromTestStructures).
        shutil.copyfile(TEMPLATE, structures_dir / "basic_block_placement.snbt")
    except OSError as exc:
        error = f"failed to prepare GameTest world: {exc}"
        return finish_not_started(
            run_dir,
            run_id,
            new_tests(),
            error,
            quiet=quiet,
            timeout_seconds=timeout_seconds,
            log_path=log_path,
        )

    # --no-daemon keeps the build out of the user's reusable Gradle daemon JVM, so
    # every process this run creates stays inside the owned session/PGID below.
    cmd = gradle_run_cmd("runGameTestServer", run_id, run_dir)
    cmd.append(f"-PaiTestInject={inject or ''}")
    exit_code, error, process_tree = run_owned_process(
        cmd,
        log_path,
        quiet,
        timeout_seconds,
        shutdown_grace_seconds,
        headless=True,
    )
    exit_code = reported_exit_code(exit_code, log_path)

    if error is None and inject is not None:
        try:
            apply_artifact_injection(run_dir, inject)
        except Exception as exc:
            error = f"fault injection {inject} failed: {exc}"
    tests, collect_error = collect_tests(run_dir, run_id)
    if error is None:
        error = collect_error
    return finish_run(
        run_dir,
        run_id,
        exit_code,
        tests,
        error,
        quiet=quiet,
        timeout_seconds=timeout_seconds,
        log_path=log_path,
        fault_injection=inject,
        process_tree=process_tree,
    )


def ask_windowed_consent(
    run_dir,
    timeout_seconds,
    consent=False,
    tests=EXPECTED_CLIENT_TESTS,
    dwell_seconds=None,
):
    """Ask once per round, before any process exists, whether a window may open.

    Returns None when allowed, otherwise the recorded refusal reason. Only an
    explicit y/yes consents; anything else, including EOF on a non-interactive
    stdin, counts as a refusal. With consent=True the caller affirms it already
    showed this notice to the user and obtained explicit approval, so the
    interactive prompt is skipped; that consent covers the first window only,
    because every rerun is a new window and is announced and asked again.
    """
    if dwell_seconds is None:
        print("本轮将打开一个真实 Minecraft 客户端窗口：")
        print(f"  世界：{CLIENT_WORLD_ID}（专用测试世界，固定种子 {CLIENT_WORLD_SEED}）")
        print(f"  运行目录：{run_dir / 'game'}")
        print("  自动操作：无头初始化世界 → QuickPlay 直接进图 → 等待世界与玩家就绪 → 写完成标记 → 正常退出")
        print("  视觉检查项：无（结束后不索取视觉反馈）")
        print(f"  超时：{timeout_seconds:g} 秒；超时只清理本轮控制器拥有的进程树")
    else:
        test = tests[0]
        print("本轮将打开一个真实 Minecraft 客户端窗口（人工视觉确认）：")
        print(f"  世界：{CLIENT_WORLD_ID}（专用测试世界，固定种子 {CLIENT_WORLD_SEED}）")
        print(f"  运行目录：{run_dir / 'game'}")
        print("  自动步骤：")
        for step in test["steps"]:
            print(f"    - {step['id']}：{step['description']}")
        print(f"  观察节奏：每次停留 {dwell_seconds:g} 秒；需要连续完成两次向右 90° 视角变化")
        print(f"  视觉检查项（共 {len(test['visual_checks'])} 项）：")
        for check in test["visual_checks"]:
            print(f"    - {check['id']}：{check['description']}")
        print("  结束方式：最终静态画面保留到您主动关闭窗口，控制器不自动结束窗口")
        print("  关窗后可选：原样重跑、停留时间翻倍重跑，或逐项反馈")
        print(
            f"  超时：{timeout_seconds:g} 秒只约束 world-init 和最终 hold marker 就绪前；"
            "进入最终保持后不再倒计时"
        )
    if consent:
        print("  同意：调用方已在启动前征得用户明确同意（--consent）")
        return None
    try:
        answer = input("允许打开该窗口吗？[y/N] ")
    except EOFError:
        return "windowed test consent unavailable (interactive confirmation required)"
    if answer.strip().lower() in ("y", "yes"):
        return None
    return "user declined windowed real-client test"


def prepare_client_game_dir(run_dir):
    """Create the run-owned game directory and its unattended-run settings."""
    game_dir = run_dir / "game"
    (game_dir / "saves").mkdir(parents=True, exist_ok=True)
    (game_dir / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    # The accessibility onboarding screen runs before QuickPlay connects and
    # needs a human click, so a fresh profile would never enter the world.
    (game_dir / "options.txt").write_text("onboardAccessibility:false\n", encoding="utf-8")
    (game_dir / "server.properties").write_text(
        f"level-name={CLIENT_WORLD_ID}\n"
        f"level-seed={CLIENT_WORLD_SEED}\n"
        "gamemode=creative\n"
        "difficulty=peaceful\n"
        "online-mode=false\n"
        "server-port=0\n",
        encoding="utf-8",
    )


def collect_world_initialization(run_dir, run_id):
    """Validate the world-init marker and the generated level.dat.

    Returns (metadata, error). Metadata is the fixed schema recorded in the run
    result; any missing, unparseable or mismatching artifact is an infrastructure
    error and must stop the run before a client can start.
    """
    metadata = {
        "world_id": CLIENT_WORLD_ID,
        "seed": CLIENT_WORLD_SEED,
        "raw_log": "world-init.log",
        "completion_marker": "world-init.json",
    }
    marker, error = read_completion_marker(run_dir, "world-init.json", run_id)
    if error is not None:
        return metadata, error
    mismatch = describe_world_mismatch(marker)
    if mismatch is not None:
        return metadata, f"world-init.json invalid: {mismatch}"
    level_data = run_dir / "game" / "saves" / CLIENT_WORLD_ID / "level.dat"
    if not level_data.is_file():
        return metadata, f"world level.dat missing: {level_data.relative_to(run_dir)}"
    return metadata, None


def initialize_client_world(run_id, run_dir, quiet, timeout_seconds, shutdown_grace_seconds):
    """Run the headless world init and collect its marker.

    Returns (exit_code, error, world_initialization). The caller must stop
    before launching a client whenever error is not None.
    """
    init_log = run_dir / "world-init.log"
    init_exit_code, error, init_tree = run_owned_process(
        gradle_run_cmd("runClientSmokeWorldInit", run_id, run_dir),
        init_log,
        quiet,
        timeout_seconds,
        shutdown_grace_seconds,
        headless=True,
    )
    init_exit_code = reported_exit_code(init_exit_code, init_log)
    init_metadata, init_error = collect_world_initialization(run_dir, run_id)
    world_initialization = dict(
        init_metadata, exit_code=init_exit_code, process_tree=init_tree
    )
    if error is None and init_exit_code != 0:
        error = f"world initialization exited with code {init_exit_code}"
    if error is None:
        error = init_error
    return init_exit_code, error, world_initialization


def read_completion_marker(run_dir, marker_name, run_id):
    """Load a stage marker and enforce the fields every stage writes.

    Returns (marker, error). Stage-specific keys stay with the caller; a missing,
    unreadable, unparseable or foreign marker is an infrastructure error.
    """
    marker_path = run_dir / marker_name
    try:
        marker_text = marker_path.read_text(encoding="utf-8")
    except FileNotFoundError:
        return None, f"{marker_name} missing: the stage produced no completion marker"
    except OSError as exc:
        return None, f"{marker_name} invalid: unreadable: {exc}"
    try:
        marker = json.loads(marker_text)
    except ValueError as exc:
        return None, f"{marker_name} invalid: unparseable: {exc}"
    if not isinstance(marker, dict):
        return None, f"{marker_name} invalid: marker is not a JSON object"
    if marker.get("run_id") != run_id:
        return None, (
            f"{marker_name} invalid: run_id {marker.get('run_id')!r} does not match {run_id!r}"
        )
    if marker.get("complete") is not True:
        return None, f"{marker_name} invalid: complete is not true"
    return marker, None


def describe_world_mismatch(marker):
    """Return how a marker's world/seed differs from the dedicated test world."""
    if marker.get("world_id") != CLIENT_WORLD_ID:
        return (
            f"world_id {marker.get('world_id')!r} does not match {CLIENT_WORLD_ID!r}"
        )
    seed = marker.get("seed")
    if isinstance(seed, bool) or seed != CLIENT_WORLD_SEED:
        return f"seed {seed!r} does not match {CLIENT_WORLD_SEED!r}"
    return None


def set_assertion_statuses(test, status, reason=None):
    for assertion in test["assertions"]:
        assertion["status"] = status
        assertion["failure_reason"] = reason


def attribute_behavior_failure(test, reason):
    """Stamp only the assertion named by a scenario '<id>: ...' reason prefix.

    The named assertion failed; the others have no confirmed outcome and stay
    not_executed. Unprefixed reasons (world/seed mismatch) fail the whole item,
    so every assertion keeps the shared verdict.
    """
    prefix = reason.split(":", 1)[0].strip()
    named = next((a for a in test["assertions"] if a["id"] == prefix), None)
    if named is None:
        set_assertion_statuses(test, "behavior_failed", reason)
        return
    for assertion in test["assertions"]:
        if assertion is named:
            assertion["status"] = "behavior_failed"
            assertion["failure_reason"] = reason
        else:
            assertion["status"] = "not_executed"
            assertion["failure_reason"] = None


def collect_client_smoke(
    run_dir, run_id, manifest=EXPECTED_CLIENT_TESTS, visual_handoff=None
):
    """Reconcile the client completion marker with its structured log evidence.

    A passed marker requires the exact load-evidence line in console.log. A marker
    that already reports a behavior failure keeps that verdict, because a
    confirmed behavior failure must not be upgraded into a collector fault.

    For a visual manifest, a passed marker must also carry the configured phase,
    dwell and action sequence, and console.log must hold the visual hold evidence
    line. Automatic collection never confirms a visual item: every visual check
    becomes pending, and only interactive user feedback may move it.
    """
    tests = new_tests(manifest)
    test = tests[0]
    marker, error = read_completion_marker(run_dir, "completion.json", run_id)
    if error is not None:
        return tests, error
    marker_tests = marker.get("tests")
    if not isinstance(marker_tests, dict) or set(marker_tests) != {test["id"]}:
        return tests, "completion.json invalid: test ID set does not match the manifest"
    status = marker_tests[test["id"]]
    if status == "behavior_failed":
        reason = marker.get("failure_reason")
        if not isinstance(reason, str) or not reason.strip():
            return tests, "completion.json invalid: behavior_failed marker has no failure_reason"
        test["status"] = "behavior_failed"
        test["failure_reason"] = reason
        attribute_behavior_failure(test, reason)
        return tests, None
    if status != "passed":
        return tests, (
            f"completion.json invalid: {test['id']} marker status {status!r} "
            "is not a recognized client outcome"
        )
    mismatch = describe_world_mismatch(marker)
    if mismatch is not None:
        return tests, f"completion.json invalid: {mismatch}"
    evidence = (
        f"AI_TEST_CLIENT_WORLD_LOADED run_id={run_id} world={CLIENT_WORLD_ID} "
        f"seed={CLIENT_WORLD_SEED} status=passed"
    )
    try:
        log_lines = (run_dir / "console.log").read_text(encoding="utf-8", errors="replace").splitlines()
    except FileNotFoundError:
        log_lines = []
    except OSError as exc:
        return tests, f"console.log unreadable: {exc}"
    if not any(evidence in line for line in log_lines):
        return tests, "console.log missing the client load evidence line: " + evidence
    if visual_handoff is not None:
        phase = marker.get("phase")
        if phase != VISUAL_PHASE:
            return tests, f"completion.json invalid: phase {phase!r} is not {VISUAL_PHASE!r}"
        dwell_ticks = marker.get("dwell_ticks")
        expected_ticks = visual_handoff["dwell_ticks"]
        if isinstance(dwell_ticks, bool) or dwell_ticks != expected_ticks:
            return tests, (
                f"completion.json invalid: dwell_ticks {dwell_ticks!r} "
                f"does not match {expected_ticks!r}"
            )
        actions = marker.get("actions")
        if actions != VISUAL_ACTIONS:
            return tests, (
                f"completion.json invalid: actions {actions!r} "
                f"do not match {VISUAL_ACTIONS!r}"
            )
        hold_evidence = (
            f"AI_TEST_VISUAL_HOLD_READY run_id={run_id} dwell_ticks={expected_ticks} "
            f"actions={','.join(VISUAL_ACTIONS)}"
        )
        if not any(hold_evidence in line for line in log_lines):
            return tests, (
                "console.log missing the visual hold evidence line: " + hold_evidence
            )
    test["status"] = "passed"
    set_assertion_statuses(test, "passed")
    if visual_handoff is not None:
        for check in test["visual_checks"]:
            check["status"] = "pending"
    return tests, None


def visual_hold_ready(run_dir, run_id, dwell_ticks):
    """Whether the client reached its final static hold after the expected sequence.

    Used only to release the launch deadline; the collector still re-validates
    every field and the evidence line before recording anything.
    """
    marker, error = read_completion_marker(run_dir, "completion.json", run_id)
    if error is not None:
        return False
    if describe_world_mismatch(marker) is not None:
        return False
    if marker.get("phase") != VISUAL_PHASE:
        return False
    marker_ticks = marker.get("dwell_ticks")
    if isinstance(marker_ticks, bool) or marker_ticks != dwell_ticks:
        return False
    if marker.get("actions") != VISUAL_ACTIONS:
        return False
    marker_tests = marker.get("tests")
    # A failed placement scenario still reaches the final hold; the human round
    # continues, so either verdict releases the launch deadline.
    return (
        isinstance(marker_tests, dict)
        and set(marker_tests) == {VISUAL_TEST_ID}
        and marker_tests[VISUAL_TEST_ID] in ("passed", "behavior_failed")
    )


def run_client_smoke(
    quiet=False,
    timeout_seconds=DEFAULT_TIMEOUT_SECONDS,
    shutdown_grace_seconds=DEFAULT_SHUTDOWN_GRACE_SECONDS,
    consent=False,
):
    """Initialize the fixed-seed world, then enter and exit it in a real client.

    Consent is asked before anything is created or launched; consent=True means
    the caller already obtained it. Each game process is bounded by the same
    owned-process runner as the GameTest path; a failure in either stage fails
    the whole run immediately and never starts the next stage.
    """
    run_id, run_dir = new_run_dir()
    log_path = run_dir / "console.log"
    tests = new_tests(EXPECTED_CLIENT_TESTS)
    refusal = ask_windowed_consent(run_dir, timeout_seconds, consent=consent)
    if refusal is not None:
        log_path.write_text(f"AI_TEST_NOT_EXECUTED: {refusal}\n", encoding="utf-8")
        return finish_run(
            run_dir,
            run_id,
            None,
            tests,
            None,
            quiet=quiet,
            timeout_seconds=timeout_seconds,
            log_path=log_path,
            junit_xml=None,
            failure_reason=refusal,
        )

    try:
        prepare_client_game_dir(run_dir)
    except OSError as exc:
        error = f"failed to prepare client world: {exc}"
        return finish_not_started(
            run_dir,
            run_id,
            tests,
            error,
            quiet=quiet,
            timeout_seconds=timeout_seconds,
            log_path=log_path,
        )
    _, error, world_initialization = initialize_client_world(
        run_id, run_dir, quiet, timeout_seconds, shutdown_grace_seconds
    )

    exit_code = None
    process_tree = None
    if error is None:
        exit_code, error, process_tree = run_owned_process(
            gradle_run_cmd("runClientSmoke", run_id, run_dir),
            log_path,
            quiet,
            timeout_seconds,
            shutdown_grace_seconds,
            headless=False,
        )
        exit_code = reported_exit_code(exit_code, log_path)
        tests, collect_error = collect_client_smoke(run_dir, run_id)
        if error is None:
            error = collect_error
    else:
        log_path.write_text(f"AI_TEST_NOT_STARTED: {error}\n", encoding="utf-8")
    return finish_run(
        run_dir,
        run_id,
        exit_code,
        tests,
        error,
        quiet=quiet,
        timeout_seconds=timeout_seconds,
        log_path=log_path,
        process_tree=process_tree,
        junit_xml=None,
        world_initialization=world_initialization,
    )


def collect_visual_feedback(checks):
    """Ask the human to confirm each visual item; never guess on EOF.

    Status is recorded as soon as it is answered, so an EOF at a later prompt
    keeps earlier answers. Items not reached remain pending, which can never
    classify as passed. Returns None when every item was answered, otherwise
    the recorded unavailability reason.
    """
    statuses = {
        "p": "passed",
        "f": "failed",
        "u": "uncertain",
        "n": "not_observed",
    }
    for check in checks:
        print(f"{check['id']}：{check['description']}")
        while True:
            try:
                answer = input("[p] 通过  [f] 失败  [u] 不确定  [n] 未观察 ")
            except EOFError:
                return VISUAL_FEEDBACK_UNAVAILABLE
            answer = answer.strip().lower()
            if answer in statuses:
                break
            print("请输入 p、f、u 或 n。")
        check["status"] = statuses[answer]
        check["feedback_source"] = "user"
        try:
            note = input("异常说明（可留空）：")
        except EOFError:
            check["note"] = None
            return VISUAL_FEEDBACK_UNAVAILABLE
        note = note.strip()
        check["note"] = note or None
    return None


def run_visual_smoke(
    quiet=False,
    timeout_seconds=DEFAULT_TIMEOUT_SECONDS,
    shutdown_grace_seconds=DEFAULT_SHUTDOWN_GRACE_SECONDS,
    consent=False,
    dwell_seconds=DEFAULT_VISUAL_DWELL_SECONDS,
):
    """Run the real-client visual handoff, one bounded round at a time.

    Each round initializes a new world, opens a new window and auto-collects
    pending visual items. Only after that does the user choose an unchanged
    rerun, a rerun with doubled dwell, or per-item feedback; every selection
    records the current round before the next one starts. The launch deadline is
    released at the final hold marker, so the static scene can wait for the user
    to close the window.
    """

    def run_round(round_dwell_seconds, first_round):
        run_id, run_dir = new_run_dir()
        log_path = run_dir / "console.log"
        dwell_ticks = visual_dwell_ticks(round_dwell_seconds)
        visual_handoff = {
            "dwell_seconds": round_dwell_seconds,
            "dwell_ticks": dwell_ticks,
            "static_hold": "until_user_closes_window",
        }
        tests = new_tests(EXPECTED_VISUAL_TESTS)

        def record(
            exit_code,
            tests,
            error,
            *,
            process_tree=None,
            world_initialization=None,
            failure_reason=None,
        ):
            return finish_run(
                run_dir,
                run_id,
                exit_code,
                tests,
                error,
                quiet=quiet,
                timeout_seconds=timeout_seconds,
                log_path=log_path,
                process_tree=process_tree,
                junit_xml=None,
                world_initialization=world_initialization,
                failure_reason=failure_reason,
                visual_handoff=visual_handoff,
            )

        refusal = ask_windowed_consent(
            run_dir,
            timeout_seconds,
            consent=consent and first_round,
            tests=EXPECTED_VISUAL_TESTS,
            dwell_seconds=round_dwell_seconds,
        )
        if refusal is not None:
            log_path.write_text(f"AI_TEST_NOT_EXECUTED: {refusal}\n", encoding="utf-8")
            return (
                record(None, tests, None, failure_reason=refusal),
                "exit",
            )

        try:
            prepare_client_game_dir(run_dir)
        except OSError as exc:
            error = f"failed to prepare client world: {exc}"
            return (
                finish_not_started(
                    run_dir,
                    run_id,
                    tests,
                    error,
                    quiet=quiet,
                    timeout_seconds=timeout_seconds,
                    log_path=log_path,
                    visual_handoff=visual_handoff,
                ),
                "exit",
            )

        _, error, world_initialization = initialize_client_world(
            run_id, run_dir, quiet, timeout_seconds, shutdown_grace_seconds
        )
        exit_code = None
        process_tree = None
        if error is None:
            cmd = gradle_run_cmd("runClientVisualSmoke", run_id, run_dir)
            cmd.append(f"-PaiTestVisualDwellTicks={dwell_ticks}")
            exit_code, error, process_tree = run_owned_process(
                cmd,
                log_path,
                quiet,
                timeout_seconds,
                shutdown_grace_seconds,
                headless=False,
                release_deadline_when=lambda: visual_hold_ready(
                    run_dir, run_id, dwell_ticks
                ),
            )
            exit_code = reported_exit_code(exit_code, log_path)
            tests, collect_error = collect_client_smoke(
                run_dir,
                run_id,
                manifest=EXPECTED_VISUAL_TESTS,
                visual_handoff=visual_handoff,
            )
            if error is None:
                error = collect_error
        else:
            log_path.write_text(f"AI_TEST_NOT_STARTED: {error}\n", encoding="utf-8")
        if error is not None or tests[0]["status"] != "passed":
            return (
                record(
                    exit_code,
                    tests,
                    error,
                    process_tree=process_tree,
                    world_initialization=world_initialization,
                ),
                "exit",
            )

        # The automatic part is done: record it as pending before asking anything.
        write_result(
            run_dir,
            run_id,
            exit_code,
            tests,
            None,
            timeout_seconds=timeout_seconds,
            process_tree=process_tree,
            junit_xml=None,
            world_initialization=world_initialization,
            visual_handoff=visual_handoff,
        )
        while True:
            try:
                choice = input(
                    "请选择：[r] 原样重跑，[s] 停留时间翻倍重跑，[f] 逐项反馈 "
                )
            except EOFError:
                return (
                    record(
                        exit_code,
                        tests,
                        None,
                        process_tree=process_tree,
                        world_initialization=world_initialization,
                        failure_reason=VISUAL_FEEDBACK_UNAVAILABLE,
                    ),
                    "exit",
                )
            choice = choice.strip().lower()
            if choice in ("r", "s", "f"):
                break
            print("请输入 r、s 或 f。")
        if choice in ("r", "s"):
            reason = (
                VISUAL_SUPERSEDED_SAME_PACE
                if choice == "r"
                else VISUAL_SUPERSEDED_SLOWER
            )
            record(
                exit_code,
                tests,
                None,
                process_tree=process_tree,
                world_initialization=world_initialization,
                failure_reason=reason,
            )
            return 0, "same" if choice == "r" else "slower"
        unavailable = collect_visual_feedback(tests[0]["visual_checks"])
        return (
            record(
                exit_code,
                tests,
                None,
                process_tree=process_tree,
                world_initialization=world_initialization,
                failure_reason=unavailable,
            ),
            "exit",
        )

    first_round = True
    while True:
        code, action = run_round(dwell_seconds, first_round)
        if action == "exit":
            return code
        first_round = False
        if action == "slower":
            dwell_seconds *= 2


def positive_seconds(value):
    try:
        seconds = float(value)
    except ValueError:
        raise argparse.ArgumentTypeError(f"invalid duration: {value!r}")
    if not math.isfinite(seconds) or seconds <= 0:
        raise argparse.ArgumentTypeError(f"duration must be finite and positive: {value!r}")
    return seconds


def main():
    parser = argparse.ArgumentParser(description="placefree unified headless test controller")
    sub = parser.add_subparsers(dest="command", required=True)
    gametest = sub.add_parser("gametest", help="run the headless GameTest smoke suite")
    gametest.add_argument(
        "--inject",
        choices=INJECTION_MODES,
        default=None,
        help="controlled fault injection for acceptance verification (test source set only)",
    )
    gametest.add_argument(
        "--quiet",
        action="store_true",
        help="keep game output in console.log and print one AI_TEST_RESULT JSON summary",
    )
    gametest.add_argument(
        "--timeout-seconds",
        type=positive_seconds,
        default=DEFAULT_TIMEOUT_SECONDS,
        help="kill the owned process tree after this many seconds (default: %(default)s)",
    )
    client_smoke = sub.add_parser(
        "client-smoke",
        help="run the real-client smoke; asks for explicit consent before any window opens",
    )
    client_smoke.add_argument(
        "--quiet",
        action="store_true",
        help="keep game output in console.log and print one AI_TEST_RESULT JSON summary",
    )
    client_smoke.add_argument(
        "--timeout-seconds",
        type=positive_seconds,
        default=DEFAULT_TIMEOUT_SECONDS,
        help="bound each game process in this run to this many seconds (default: %(default)s)",
    )
    client_smoke.add_argument(
        "--consent",
        action="store_true",
        help="skip the interactive prompt; the caller affirms it already showed the notice and obtained explicit user consent",
    )
    visual_smoke = sub.add_parser(
        "visual-smoke",
        help="open the real client for a paced visual handoff and per-item human feedback",
    )
    visual_smoke.add_argument(
        "--quiet",
        action="store_true",
        help="keep game output in console.log and print one AI_TEST_RESULT JSON summary per round",
    )
    visual_smoke.add_argument(
        "--timeout-seconds",
        type=positive_seconds,
        default=DEFAULT_TIMEOUT_SECONDS,
        help="bound world-init and the launch before the final hold marker (default: %(default)s)",
    )
    visual_smoke.add_argument(
        "--consent",
        action="store_true",
        help="skip the first interactive prompt only; every user-requested rerun shows the notice and asks again",
    )
    visual_smoke.add_argument(
        "--dwell-seconds",
        type=positive_seconds,
        default=DEFAULT_VISUAL_DWELL_SECONDS,
        help="pause before each 90-degree turn and before the final hold (default: %(default)s)",
    )
    args = parser.parse_args()
    if args.command == "gametest":
        sys.exit(
            run_gametest(
                inject=args.inject,
                quiet=args.quiet,
                timeout_seconds=args.timeout_seconds,
            )
        )
    if args.command == "client-smoke":
        sys.exit(
            run_client_smoke(
                quiet=args.quiet,
                timeout_seconds=args.timeout_seconds,
                consent=args.consent,
            )
        )
    if args.command == "visual-smoke":
        sys.exit(
            run_visual_smoke(
                quiet=args.quiet,
                timeout_seconds=args.timeout_seconds,
                consent=args.consent,
                dwell_seconds=args.dwell_seconds,
            )
        )


if __name__ == "__main__":
    main()
