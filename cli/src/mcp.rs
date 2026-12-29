//! The same requests over the Model Context Protocol on stdio. Starts without a game.

use crate::link::{Cancel, Error, Images};
use crate::lifecycle::Launches;
use crate::request::{Batch, Request, Shot, tools};
use crate::scenario;
use serde_json::{Value, json};
use std::collections::HashMap;
use std::io::{self, BufRead, Write};
use std::sync::{Arc, Mutex};
use std::thread;

const VERSIONS: [&str; 4] = ["2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05"];
const INSTRUCTIONS: &str = "Drives a Better than Adventure! 8.0.1 client or dedicated server from this Gradle mod checkout. Flat worlds have grass at Y=6. Call mc_run \
{\"action\":\"start\",\"name\":\"...\"} to start one without a window or sound in its own test world, then mc_wait \
{\"for\":\"ready\"}, and mc_run {\"action\":\"stop\"} when done. A first start can take minutes. A game that the user or a shell \
started with `btadev start` or `./gradlew -I \"$BTADEV_HOME/dev.gradle\" btadevClient` works too, and shows a window if the user wants to \
watch. mc_run never stops that one. Calls act on a private test world. BTA single-player has one world. Use state registry block or item for IDs. Screen actions \
need the revision from mc_tree. For more than a few steps use mc_batch, which runs btadev commands in one call, also test files: \
{\"commands\":[\"interact 0 7 2\",\"wait screen ScreenContainer\",\"tree\",\"click slot 0 --revision {revision}\"]}. To wait for \
time or any condition: mc_wait ticks and until. mc_state {\"target\":\"logs\"} has the game's log, and {\"target\":\"sounds\"} recent sound requests. \
After editing assets, recipes or Java, call mc_reload, with changed for everything edited. For registry changes, restart_required, or code that already ran such \
as registering a block or item, stop the game and start it again.";

fn base64(bytes: &[u8]) -> String {
    const ALPHABET: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity(bytes.len().div_ceil(3) * 4);
    for chunk in bytes.chunks(3) {
        let bits = chunk.iter().fold(0u32, |n, b| n << 8 | u32::from(*b)) << (8 * (3 - chunk.len()));
        for i in 0..4 {
            out.push(if i <= chunk.len() { ALPHABET[(bits >> (18 - 6 * i)) as usize & 63] as char } else { '=' });
        }
    }
    out
}

fn write(message: &Value) {
    let mut out = io::stdout().lock();
    // A host that stopped reading has closed stdin too, which ends the process.
    let _ = writeln!(out, "{message}").and_then(|()| out.flush());
}

fn call(launches: &Launches, params: &Value, cancel: &Cancel) -> Result<Vec<Value>, Error> {
    let name = params["name"].as_str().unwrap_or_default();
    let args = params.get("arguments").cloned().unwrap_or(json!({}));
    let fields = args.as_object().ok_or_else(|| crate::usage("arguments must be an object"))?;
    if let Some((key, _)) = fields.iter().find(|(_, value)| value.is_null()) {
        return Err(crate::usage(format!("omit {key} instead of passing null")));
    }
    if name == "mc_run" {
        let allowed: &[&str] = match args["action"].as_str() {
            Some("start") => &["action", "name", "server", "size", "terrain", "seed", "fresh"],
            Some("stop") => &["action", "name", "timeout_ms"],
            Some("status" | "select") => &["action", "name"],
            _ => return Err(crate::usage("action is required: start, status, stop or select")),
        };
        if let Some(extra) = fields.keys().find(|k| !allowed.contains(&k.as_str())) {
            return Err(crate::usage(format!("unexpected argument {extra} for mc_run {}", args["action"])));
        }
        return launches.handle(args, cancel).map(|status| vec![json!({"type": "text", "text": status.to_string()})]);
    }
    if name == "mc_batch" {
        let batch: Batch = serde_json::from_value(args).map_err(|e| Error::new("bad_request", e.to_string()))?;
        if batch.timeout_ms.is_some_and(|ms| ms == 0 || u128::from(ms) > crate::link::MAX_TIMEOUT.as_millis()) {
            return Err(crate::usage("timeout_ms must be between 1 and 3600000"));
        }
        let lines = batch.commands;
        crate::validate_batch(&lines)?;
        let mut steps = vec![];
        let failed = scenario::batch(&launches.run()?, &lines, batch.fresh, batch.keep_going, batch.timeout_ms, cancel, |step| steps.push(step))?;
        if failed > 0 {
            let message = format!("{failed} of {} commands failed", lines.len());
            return Err(Error { code: "batch_failed".into(), message, detail: Some(json!({"steps": steps, "not_run": lines.len().saturating_sub(steps.len())})) });
        }
        return Ok(vec![json!({"type": "text", "text": json!({"steps": steps}).to_string()})]);
    }
    let request = Request::from_tool(name, args).map_err(|e| Error::new("bad_request", e))?;
    let run = launches.run()?;
    let (mut result, mut images) = crate::dispatch(&run, &request, cancel)?;
    if let (Request::Shot(Shot { out: Some(out), .. }), Images::One(png)) = (&request, &images) {
        let file = run.root.join(out);
        std::fs::write(&file, png).map_err(|e| Error::new("write_failed", format!("{}: {e}", file.display())))?;
        result["file"] = json!(file);
        images = Images::None;
    }
    let mut content = vec![json!({"type": "text", "text": result.to_string()})];
    if let Images::One(png) = images {
        content.insert(0, json!({"type": "image", "data": base64(&png), "mimeType": "image/png"}));
    }
    Ok(content)
}

pub fn serve() {
    let active: Arc<Mutex<HashMap<String, Cancel>>> = Arc::default();
    let launches: Arc<Launches> = Arc::default();
    for line in io::stdin().lock().lines() {
        let Ok(line) = line else { break };
        if line.trim().is_empty() {
            continue;
        }
        let Ok(message) = serde_json::from_str::<Value>(&line) else {
            write(&json!({"jsonrpc": "2.0", "id": null, "error": {"code": -32700, "message": "parse error"}}));
            continue;
        };
        let method = message["method"].as_str().unwrap_or_default();
        let params = message.get("params").cloned().unwrap_or(json!({}));
        let Some(id) = message.get("id").cloned() else {
            if method == "notifications/cancelled" {
                if let Some(cancel) = active.lock().unwrap().get(&params["requestId"].to_string()) {
                    cancel.cancel();
                }
            }
            continue;
        };
        let result = match method {
            "initialize" => {
                let wanted = params["protocolVersion"].as_str().unwrap_or_default();
                let version = VERSIONS.iter().find(|v| **v == wanted).unwrap_or(&VERSIONS[0]);
                Ok(json!({
                    "protocolVersion": version,
                    "capabilities": {"tools": {}},
                    "serverInfo": {"name": "btadev", "version": env!("CARGO_PKG_VERSION")},
                    "instructions": INSTRUCTIONS,
                }))
            }
            "ping" => Ok(json!({})),
            "tools/list" => Ok(json!({"tools": tools().into_iter()
                .map(|(name, description, schema)| json!({"name": name, "description": description, "inputSchema": schema}))
                .collect::<Vec<_>>()})),
            "tools/call" => {
                // On its own thread, so a long wait does not hold up the next action.
                let key = id.to_string();
                let cancel = Cancel::default();
                active.lock().unwrap().insert(key.clone(), cancel.clone());
                let active = active.clone();
                let launches = launches.clone();
                thread::spawn(move || {
                    let result = match call(&launches, &params, &cancel) {
                        Ok(content) => json!({"content": content}),
                        Err(error) => json!({"content": [{"type": "text", "text": json!({"error": error}).to_string()}], "isError": true}),
                    };
                    active.lock().unwrap().remove(&key);
                    write(&json!({"jsonrpc": "2.0", "id": id, "result": result}));
                });
                continue;
            }
            _ => Err(json!({"code": -32601, "message": format!("unknown method {method}")})),
        };
        write(&match result {
            Ok(result) => json!({"jsonrpc": "2.0", "id": id, "result": result}),
            Err(error) => json!({"jsonrpc": "2.0", "id": id, "error": error}),
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn invalid_tool_calls_fail_before_run_selection() {
        let launches = Launches::default();
        for (name, args) in [
            ("mc_run", json!({"action":"select","fresh":true})),
            ("mc_run", json!({"action":"status","server":false})),
            ("mc_run", json!({"action":"stop","size":"800x600"})),
            ("mc_run", json!({"action":"start","fresh":null})),
            ("mc_batch", json!({"commands":["state"],"timeout_ms":0})),
            ("mc_batch", json!({"commands":["state"],"timeout_ms":3600001})),
            ("mc_batch", json!({"commands":[],"fresh":true})),
            ("mc_batch", json!({"commands":["state","invalid"],"fresh":true})),
            ("mc_state", json!([])),
        ] {
            let error = call(&launches, &json!({"name":name,"arguments":args}), &Cancel::default()).unwrap_err();
            assert_eq!(error.code, "bad_request", "{name} {args}");
        }
    }

    #[test]
    fn tool_schemas_include_new_fields() {
        let tools = tools();
        let schema = |name| &tools.iter().find(|t| t.0 == name).unwrap().2;
        assert_eq!(schema("mc_run")["properties"]["server"]["type"], "boolean");
        assert_eq!(schema("mc_batch")["properties"]["timeout_ms"]["type"], "integer");
        assert_eq!(schema("mc_batch")["required"], json!(["commands"]));
    }

    #[test]
    fn base64_pads() {
        assert_eq!(super::base64(b""), "");
        assert_eq!(super::base64(b"f"), "Zg==");
        assert_eq!(super::base64(b"fo"), "Zm8=");
        assert_eq!(super::base64(b"foobar"), "Zm9vYmFy");
    }
}
