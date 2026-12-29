//! The requests shared by the CLI and MCP. The game validates and runs them.

use schemars::JsonSchema;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

pub type Pos = [i32; 3];

macro_rules! args {
    ($(#[$meta:meta])* $name:ident { $($(#[$fmeta:meta])* $field:ident : $ty:ty),* $(,)? }) => {
        $(#[$meta])*
        #[derive(Clone, Debug, Default, Serialize, Deserialize, JsonSchema)]
        #[serde(deny_unknown_fields, default)]
        pub struct $name {
            $($(#[$fmeta])* #[serde(skip_serializing_if = "Option::is_none")] pub $field: Option<$ty>,)*
            /// Game request deadline in milliseconds (1 to 3600000).
            #[serde(skip_serializing_if = "Option::is_none")]
            pub timeout_ms: Option<u64>,
        }
    };
}

macro_rules! names {
    ($name:ident { $($(#[$meta:meta])* $variant:ident),* $(,)? }) => {
        #[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize, JsonSchema)]
        #[serde(rename_all = "snake_case")]
        pub enum $name { $($(#[$meta])* $variant),* }
    };
}

names!(StateTarget {
    Summary, Player, Block, Inventory, Entity, Events, Target, Environment, Region,
    #[serde(alias = "entities")] Nearby, Nbt,
    Components, Registry, Tag, Recipe, Resource, Sounds, Performance, Logs, Navigation, Mining, Redstone, Menu, Options, Keys,
});
names!(Side { Server, Client });
names!(Ground { Flat, Normal });
names!(TreeView { Screen, Tooltip });
names!(ActAction {
    Look, Move, Use, Attack, Place, Interact, Key, Close, Click, Type, Hover, Drag, Scroll, Dig, Goto, Follow, SetOption, ResetOptions, BindKey, ResetKeys,
});
names!(WorldAction { Command, Teleport, Setblock, Give, Seed, Save, Reset, Stop, Events });
names!(WaitFor { Ready, Ticks, Until, Screen, Block, Event, Sound, Pause, Step, Resume, TickRate, Frames });
names!(ShotAction { Shot, Capture, Orbit, Pose, CameraReset, Hitboxes, ChunkBorders, Highlight, ClearHighlights });
names!(RecordAction { Record, Start, Stop });
names!(TraceAction { Start, Stop });
names!(LaunchAction { Start, Status, Stop, Select });
names!(Stage { Final, World, Ui });
names!(ReloadAction { Assets, Data, Java, TweakList, TweakSet, TweakReset, Changed });
/// Least severe first.
#[derive(Clone, Copy, Debug, PartialEq, PartialOrd, Serialize, Deserialize, JsonSchema)]
#[serde(rename_all = "snake_case")]
pub enum Level {
    Debug,
    Info,
    Warn,
    Error,
}
names!(Button { Left, Right, Middle });
names!(Direction { Forward, Back, Left, Right, Jump, Sneak });
names!(Face { Up, Down, North, South, East, West });

args!(State {
    /// Defaults to summary. Use registry for block and item IDs, menu for open slots and container data,
    /// navigation for a mob's path, mining for break progress estimates and redstone for per-face signals.
    /// Options and keys list temporary settings and mappings. Events and sounds have cursors.
    /// Logs read files even after exit and accept only level, contains, limit and after.
    target: StateTarget,
    /// Block position for block, mining, redstone, inventory, environment, nbt, the centre of nearby, or the first corner of region.
    /// inventory without a position reads the player.
    pos: Pos,
    /// Opposite inclusive corner for region (at most 4096 blocks).
    to: Pos,
    /// BTA runtime entity ID for entity, navigation or nbt.
    #[serde(alias = "entity")]
    uuid: String,
    /// Dimension ID. Defaults to the player's dimension, or the overworld without a player.
    dimension: String,
    /// Both sides read BTA's local world.
    side: Side,
    /// Radius in blocks for nearby, which lists the entities around the player or pos.
    radius: f64,
    /// Entity type for nearby, such as minecraft:pig.
    #[serde(rename = "type")]
    entity_type: String,
    /// Event types for events, separated by commas: screen, block, block_break, crafted, pickup, damage, death, chat, mod IDs.
    event: String,
    /// Registry for registry or tag, such as item or minecraft:item.
    registry: String,
    /// Tag, recipe or resource file ID, or one registry entry. With sounds, events, options or keys, only this one.
    id: String,
    /// Only registry entries in this namespace.
    namespace: String,
    /// Menu slot for menu or components, from tree. Omit to read the held item.
    slot: i32,
    /// Screen revision from tree. Required for components with slot, optional for menu.
    revision: i64,
    /// Cursor returned by an earlier call to events, sounds or logs. Returns only what came later.
    after: String,
    /// Maximum number of events, sounds, path nodes or entries.
    limit: u32,
    /// Least severe log level for logs, info by default.
    level: Level,
    /// Only log entries or key mappings with this text.
    contains: String,
});

args!(Tree {
    /// screen (default) lists the open screen. tooltip returns the tooltip drawn in the last frame.
    view: TreeView,
});

args!(Act {
    /// look: yaw/pitch, pos, at or uuid. move: direction and ticks. use, attack: hold for ticks, 1 by default.
    /// place: put the held block at pos, against a visible neighbour. interact: aim at pos and use
    /// it with the held item. dig: hold attack on pos until it breaks.
    /// key: a key such as escape, e or f3, or a mapping such as key.jump. close: close whatever screen
    /// is open, if any, where escape would open the pause menu if there is none. click, hover, drag,
    /// scroll: slot, widget, part or xy on the open screen, with its revision. type: text.
    /// goto: walk to pos around obstacles, with steps, jumps and short drops. follow: walk straight
    /// after an entity.
    /// set_option: change option to value for this test. bind_key: give mapping another key. Both apply at once, are
    /// never saved, and end with reset_options and reset_keys, for one or all, or when the world closes.
    action: ActAction,
    /// Block position.
    pos: Pos,
    /// Exact point to look at.
    at: [f64; 3],
    /// Positions goto passes on the way, in order.
    via: Vec<Pos>,
    /// Face to aim at. By default the first visible reachable face.
    face: Face,
    yaw: f32,
    pitch: f32,
    direction: Direction,
    /// Client ticks to hold an input, 1 to 1200. With follow, how long to follow, 200 by default.
    ticks: u32,
    /// Hold sprint while moving.
    sprint: bool,
    /// Menu slot ID from tree.
    slot: i32,
    /// Widget ID from tree.
    widget: i32,
    /// Part ID from tree, for something a mod draws itself.
    part: String,
    /// GUI-scaled screen coordinates.
    xy: [f64; 2],
    /// Destination slot for drag.
    to_slot: i32,
    /// Destination coordinates for drag.
    to_xy: [f64; 2],
    /// Screen revision returned by tree. Stale revisions are refused.
    revision: i64,
    button: Button,
    /// Keys to hold meanwhile, such as shift, control or alt.
    #[serde(alias = "hold")]
    modifiers: Vec<String>,
    /// Two clicks in quick succession.
    double: bool,
    /// Key to press. With bind_key the new one, none, or default.
    key: String,
    /// Option ID from mc_state options, such as guiScale.
    option: String,
    /// New option value: a number, true or false, or a name.
    value: Value,
    /// Key mapping for bind_key and reset_keys, such as key.jump.
    mapping: String,
    text: String,
    /// With type: replace what the text field holds instead of adding to it.
    replace: bool,
    /// With look: turn smoothly for this many seconds.
    over: f64,
    /// Scroll steps, positive is up. Without an open screen this moves the hotbar selection.
    amount: f64,
    /// Entity to look at, interact with, attack or follow.
    #[serde(alias = "entity")]
    uuid: String,
});

args!(World {
    /// Run BTA commands, teleport, set a block, give an item or seed the world random generator.
    /// Events selects optional event types to record. Save persists the test world. Reset replaces it including the player. Stop saves and exits.
    action: WorldAction,
    /// Command text, without a leading slash.
    command: String,
    /// Both sides use BTA's local command dispatcher.
    side: Side,
    /// Teleport destination. The feet are placed here.
    to: [f64; 3],
    yaw: f32,
    pitch: f32,
    /// Block position for setblock.
    pos: Pos,
    /// Block state for setblock, such as minecraft:block/chest_planks_oak.
    block: String,
    /// Registered BTA item ID.
    item: String,
    count: u32,
    /// Any whole number from 0 to 2147483647.
    seed: u32,
    /// With events, all of these to record from now on: game_event, projectile_hit. Empty for none, as at the start. Other types always are.
    events: Vec<String>,
    dimension: String,
});

args!(Wait {
    /// ready: world loaded and, on a client, a player and a rendered frame. ticks: let `ticks` game ticks pass, also in
    /// a paused world. until: repeat `command` every tick until it succeeds, or until its result matches `result`, and
    /// fail with not_met after `ticks` or at the timeout. With `rate` faster than real time. screen, block, event:
    /// that condition. sound: one requested from BTA's sound engine. pause, step, resume: freeze the game simulation, run exactly `ticks` more
    /// ticks, continue. tick_rate: run `ticks` ticks at up to `rate` per second. frames: let the
    /// client draw `frames` more frames and return their times.
    #[serde(rename = "for")]
    condition: WaitFor,
    /// Menu type, exact title or class from tree, or none.
    screen: String,
    pos: Pos,
    /// Block ID to wait for at pos.
    block: String,
    /// Command for until: a condition such as "if block 0 7 2 minecraft:block/glowstone", or any other command.
    command: String,
    /// With until: the result to wait for, a number or a range such as 5.. or 1..3.
    result: String,
    /// Event type: screen, block, block_break, crafted, pickup, damage, death, chat, mod IDs, or any. Several are separated by commas.
    event: String,
    /// Sound ID such as step.grass, whichever of its files is picked. Omit for any.
    sound: String,
    /// Event cursor, also from sounds. Retained events after it match immediately.
    after: String,
    /// Game ticks to pass, or for until the most to wait.
    ticks: u32,
    /// Ticks per second for tick_rate and until, up to 10000.
    rate: f32,
    /// Frames for frames.
    frames: u32,
    dimension: String,
});

args!(Shot {
    /// shot (default) returns the next completed frame. capture saves consecutive frames as
    /// numbered PNGs and returns their directory. orbit and pose move the camera without the
    /// player until camera_reset. hitboxes and chunk_borders toggle overlays. highlight outlines
    /// a block or entity.
    action: ShotAction,
    /// final (default) is the whole frame. world leaves out the HUD and screens. ui is only those,
    /// on a transparent background.
    stage: Stage,
    /// With capture: schedule simulation ticks at the selected frame rate.
    fixed: bool,
    /// Frames per second for fixed, 60 by default.
    fps: u32,
    /// With fixed, seed the world random generator.
    seed: u32,
    /// Framebuffer pixels: x, y, width, height.
    crop: [u32; 4],
    /// Frames to capture, 1 to 600.
    frames: u32,
    /// Block to orbit or highlight.
    pos: Pos,
    /// Entity to highlight.
    #[serde(alias = "entity")]
    uuid: String,
    /// Camera position for pose.
    at: [f64; 3],
    yaw: f32,
    pitch: f32,
    /// Orbit distance in blocks, 5 by default.
    distance: f32,
    /// Orbit speed in degrees per second, 0 for a still view.
    speed: f32,
    /// Overlay state.
    on: bool,
    /// How long a camera, overlay or highlight lasts, 60 by default.
    seconds: f32,
    /// With pose: move there smoothly for this many seconds, from the last pose or the player's eyes.
    over: f32,
    /// With shot: write the PNG to this file, relative to the project, instead of returning it.
    out: String,
});

args!(Record {
    /// record (default) films `seconds` and returns when the video is done. start returns once
    /// filming, and stop ends it and returns the file. Needs ffmpeg.
    action: RecordAction,
    /// File ending in .mp4 or .webm. By default a new one in the run directory.
    out: String,
    seconds: f32,
    /// Frames per second of the video, 60 by default.
    fps: u32,
    /// final (default) is the whole frame. world leaves out the HUD and screens. ui is only those,
    /// transparent in a .webm.
    stage: Stage,
    /// Framebuffer pixels: x, y, width, height.
    crop: [u32; 4],
    /// Schedule simulation ticks at the selected frame rate.
    fixed: bool,
    /// With fixed, seed the world random generator.
    seed: u32,
    /// false leaves the sound out. Otherwise the video has what the player hears, and the reply says how loud it is.
    /// Not available from a game with a window.
    sound: bool,
});

args!(Trace {
    /// start begins measuring where BTA spends its frame time. stop writes a trace for
    /// Perfetto or chrome://tracing and returns the most expensive sections.
    action: TraceAction,
    /// Sections to return, by their own time.
    limit: u32,
});

args!(Reload {
    /// Reload supported recipe JSON with data. Registry edits require a restart. Assets read the project's source
    /// file and report when the new content is in use, with one reload for all of ids. Without an ID they take every file
    /// edited since the last reload. changed: java, data and assets, whatever was edited. java: compile edited sources and replace
    /// their classes, mixins included. mc_state says in java_reload whether the game's Java takes "any
    /// change" or only new "method bodies" and refuses the rest with restart_required. tweak_*: values a mod exposes for development.
    action: ReloadAction,
    /// File ID such as example:textures/block/lamp.png, or a tweak ID.
    id: String,
    /// Several file IDs, instead of id.
    ids: Vec<String>,
    /// Bundled packs require a restart on BTA.
    pack: String,
    /// New tweak value.
    value: Value,
});

args!(Launching {
    /// start launches the project's headless client or dedicated server and returns at once, then use mc_wait ready. Starting a run
    /// again that this server already started only reports it. status tells how far a run is and why a launch failed.
    /// stop saves and ends a game that this MCP server started. timeout_ms applies only to stop. select makes the other tools use a run that is already there.
    action: LaunchAction,
    /// Run with a test world of its own: 1 to 24 letters, digits, - or _. By default the one in use. start and select
    /// make it the one that all other tools use.
    name: String,
    /// With start, launch a dedicated BTA server instead of a client.
    server: bool,
    /// Framebuffer size of a new client, such as 1280x720. 854x480 by default.
    size: String,
    /// What a new test world is made of: flat, the default, or normal.
    terrain: Ground,
    /// Seed of normal terrain, 0 by default.
    seed: i64,
    /// Delete the run's test world first, which also allows other terrain.
    fresh: bool,
});

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
pub struct Batch {
    /// Commands of the btadev command line, each without the word btadev, such as "setblock 0 7 2 minecraft:block/chest_planks_oak", or
    /// lines of a test file: expect PATH == VALUE, let NAME = PATH, fails CODE COMMAND, try COMMAND. {revision} and
    /// other {names} stand for values of earlier results. Also for test FILE..., sheet and diff.
    pub commands: Vec<String>,
    /// Continue after a step that failed.
    #[serde(default)]
    pub keep_going: bool,
    /// Reset the test world first.
    #[serde(default)]
    pub fresh: bool,
    /// Default game request timeout for each command, 1..3600000 ms. An explicit --timeout on a step wins.
    pub timeout_ms: Option<u64>,
}

#[derive(Clone, Debug)]
pub enum Request {
    State(State),
    Tree(Tree),
    Act(Act),
    World(World),
    Wait(Wait),
    Shot(Shot),
    Record(Record),
    Trace(Trace),
    Reload(Reload),
}

/// Tool name, description, and a schema built from the types above.
pub fn tools() -> Vec<(&'static str, &'static str, Value)> {
    fn schema<T: JsonSchema>() -> Value {
        let settings = schemars::generate::SchemaSettings::draft2020_12().with(|s| {
            s.inline_subschemas = true;
            s.meta_schema = None;
        });
        let mut value = settings.into_generator().into_root_schema_for::<T>().to_value();
        simplify(&mut value);
        if let Some(object) = value.as_object_mut() {
            object.remove("title");
        }
        value
    }
    vec![
        ("mc_run", "Start a headless BTA client or dedicated server, check startup, or stop it. Games started here also stop when this server ends. Others are left alone.", schema::<Launching>()),
        ("mc_state", "Read the running game: readiness, player, blocks, inventories, menus, entities, navigation, mining, redstone, options, keys, registries, tags, recipes, resources, sounds, frame and tick times, recent events and logs.", schema::<State>()),
        ("mc_tree", "List the open screen: menu type, slots, widgets, labels, bounds and the revision that screen actions need. Mods can also name what they draw themselves, on a screen or the HUD, as parts. Other custom drawing is only visible in mc_screenshot.", schema::<Tree>()),
        ("mc_act", "Give the player real input: look, move, use, attack, place, interact, dig, keys, and mouse actions on the open screen. Also set temporary options and key bindings.", schema::<Act>()),
        ("mc_world", "Run BTA commands and set up the private test world, choose event types to record, reset or save it, or stop the game.", schema::<World>()),
        ("mc_wait", "Wait for a number of ticks or a condition in the game, or control simulation time: pause, step, resume, tick_rate.", schema::<Wait>()),
        ("mc_screenshot", "Capture the next completed game frame, or a sequence of frames, and control the debug camera and overlays.", schema::<Shot>()),
        ("mc_record", "Film the game to a video file.", schema::<Record>()),
        ("mc_trace", "Find out which code takes the time in frames and ticks.", schema::<Trace>()),
        ("mc_batch", "Run several btadev commands and checks in one call, up to the first that fails. Much faster than one call each. Returns each step's result.", schema::<Batch>()),
        ("mc_reload", "Apply edited Java, assets or recipes to the live game, or change a development value a mod exposes.", schema::<Reload>()),
    ]
}

/// Optional fields are simply not required. Dropping `null` and numeric formats keeps the schemas short.
fn simplify(value: &mut Value) {
    match value {
        Value::Object(map) => {
            map.remove("format");
            if map.get("default") == Some(&Value::Null) {
                map.remove("default");
            }
            if let Some(Value::Array(types)) = map.get_mut("type") {
                types.retain(|t| t != "null");
                if types.len() == 1 {
                    let only = types.remove(0);
                    map.insert("type".into(), only);
                }
            }
            if let Some(Value::Array(options)) = map.get_mut("anyOf") {
                options.retain(|o| o != &json!({"type": "null"}));
                if options.len() == 1 {
                    if let Value::Object(only) = options.remove(0) {
                        map.remove("anyOf");
                        for (key, item) in only {
                            map.entry(key).or_insert(item);
                        }
                    }
                }
            }
            if let Some(Value::Array(names)) = map.get_mut("enum") {
                names.retain(|n| !n.is_null());
            }
            map.values_mut().for_each(simplify);
        }
        Value::Array(items) => items.iter_mut().for_each(simplify),
        _ => {}
    }
}

impl Reload {
    /// Several files take one reload together.
    pub fn files(action: ReloadAction, mut ids: Vec<String>, pack: Option<String>) -> Reload {
        let id = if ids.len() == 1 { ids.pop() } else { None };
        Reload { action: Some(action), ids: (id.is_none() && !ids.is_empty()).then_some(ids), id, pack, ..Reload::default() }
    }
}

impl Request {
    /// These operations are handled or rewritten before the bridge can check their arguments.
    pub fn validate_local(&self) -> Result<(), String> {
        let only = |allowed: &[&str]| {
            let args = self.args();
            for key in args.as_object().unwrap().keys() {
                if !allowed.contains(&key.as_str()) {
                    return Err(format!("unexpected argument {key} for this operation"));
                }
            }
            Ok(())
        };
        match self {
            Request::State(s) if s.target == Some(StateTarget::Logs) => {
                only(&["target", "level", "contains", "limit", "after"])?;
                if let Some(cursor) = &s.after
                    && !cursor.split_once(':').is_some_and(|(id, offset)| id.parse::<u64>().is_ok() && offset.parse::<u64>().is_ok())
                {
                    return Err("expected a cursor from logs".into());
                }
                if s.limit == Some(0) {
                    return Err("log limit must be positive".into());
                }
            }
            Request::Reload(r) if r.action == Some(ReloadAction::Changed) => only(&["action", "timeout_ms"])?,
            Request::Wait(_) if self.is_wait_ready() => only(&["for", "timeout_ms"])?,
            Request::World(_) if self.is_stop() => only(&["action", "timeout_ms"])?,
            Request::Shot(s) if s.out.is_some() => {
                if s.action.unwrap_or(ShotAction::Shot) != ShotAction::Shot || s.out.as_ref().is_some_and(|v| v.trim().is_empty()) {
                    return Err("out needs a file name and is only valid with shot".into());
                }
            }
            Request::Record(r) if r.action == Some(RecordAction::Stop) => only(&["action", "timeout_ms"])?,
            Request::Record(r) => {
                if r.seconds.is_none() && r.action != Some(RecordAction::Start) {
                    return Err("give seconds, or use start and stop".into());
                }
                if r.seconds.is_some_and(|v| !(0.05..=3600.0).contains(&v)) {
                    return Err("seconds must be between 0.05 and 3600".into());
                }
                if r.fps.is_some_and(|v| !(1..=240).contains(&v)) {
                    return Err("fps must be between 1 and 240".into());
                }
                if r.seed.is_some_and(|v| r.fixed != Some(true) || v > i32::MAX as u32) {
                    return Err("seed requires fixed and must be between 0 and 2147483647".into());
                }
                if r.crop.is_some_and(|[_, _, w, h]| w == 0 || h == 0) {
                    return Err("crop width and height must be positive".into());
                }
            }
            _ => {}
        }
        Ok(())
    }

    pub fn tool(&self) -> &'static str {
        match self {
            Request::State(_) => "mc_state",
            Request::Tree(_) => "mc_tree",
            Request::Act(_) => "mc_act",
            Request::World(_) => "mc_world",
            Request::Wait(_) => "mc_wait",
            Request::Shot(_) => "mc_screenshot",
            Request::Record(_) => "mc_record",
            Request::Trace(_) => "mc_trace",
            Request::Reload(_) => "mc_reload",
        }
    }

    /// What the game is asked. It knows recordings as another way to capture frames.
    pub fn wire(&self) -> (&'static str, Value) {
        let mut args = self.args();
        let map = args.as_object_mut().expect("arguments are an object");
        map.remove("timeout_ms");
        if let Request::Record(record) = self {
            map.remove("out");
            let action = if record.action == Some(RecordAction::Stop) { "record_stop" } else { "record" };
            map.insert("action".into(), json!(action));
            return ("mc_screenshot", args);
        }
        if let Request::Shot(_) = self {
            map.remove("out");
        }
        (self.tool(), args)
    }

    pub fn from_tool(tool: &str, args: Value) -> Result<Request, String> {
        let bad = |e: serde_json::Error| e.to_string();
        Ok(match tool {
            "mc_state" => Request::State(serde_json::from_value(args).map_err(bad)?),
            "mc_tree" => Request::Tree(serde_json::from_value(args).map_err(bad)?),
            "mc_act" => Request::Act(serde_json::from_value(args).map_err(bad)?),
            "mc_world" => Request::World(serde_json::from_value(args).map_err(bad)?),
            "mc_wait" => Request::Wait(serde_json::from_value(args).map_err(bad)?),
            "mc_screenshot" => Request::Shot(serde_json::from_value(args).map_err(bad)?),
            "mc_record" => Request::Record(serde_json::from_value(args).map_err(bad)?),
            "mc_trace" => Request::Trace(serde_json::from_value(args).map_err(bad)?),
            "mc_reload" => Request::Reload(serde_json::from_value(args).map_err(bad)?),
            _ => return Err(format!("unknown tool {tool}")),
        })
    }

    pub fn args(&self) -> Value {
        match self {
            Request::State(a) => json!(a),
            Request::Tree(a) => json!(a),
            Request::Act(a) => json!(a),
            Request::World(a) => json!(a),
            Request::Wait(a) => json!(a),
            Request::Shot(a) => json!(a),
            Request::Record(a) => json!(a),
            Request::Trace(a) => json!(a),
            Request::Reload(a) => json!(a),
        }
    }

    pub fn timeout_ms(&self) -> Option<u64> {
        match self {
            Request::State(a) => a.timeout_ms,
            Request::Tree(a) => a.timeout_ms,
            Request::Act(a) => a.timeout_ms,
            Request::World(a) => a.timeout_ms,
            Request::Wait(a) => a.timeout_ms,
            Request::Shot(a) => a.timeout_ms,
            Request::Record(a) => a.timeout_ms,
            Request::Trace(a) => a.timeout_ms,
            Request::Reload(a) => a.timeout_ms,
        }
    }

    pub fn set_timeout(&mut self, timeout_ms: Option<u64>) {
        *match self {
            Request::State(a) => &mut a.timeout_ms,
            Request::Tree(a) => &mut a.timeout_ms,
            Request::Act(a) => &mut a.timeout_ms,
            Request::World(a) => &mut a.timeout_ms,
            Request::Wait(a) => &mut a.timeout_ms,
            Request::Shot(a) => &mut a.timeout_ms,
            Request::Record(a) => &mut a.timeout_ms,
            Request::Trace(a) => &mut a.timeout_ms,
            Request::Reload(a) => &mut a.timeout_ms,
        } = timeout_ms;
    }

    pub fn is_wait_ready(&self) -> bool {
        matches!(self, Request::Wait(w) if w.condition == Some(WaitFor::Ready))
    }

    pub fn is_stop(&self) -> bool {
        matches!(self, Request::World(w) if w.action == Some(WorldAction::Stop))
    }
}
