"""MCP checks for a fresh disposable client. Call check(host) after mc_wait ready."""


def check(host, save=None):
    def options(**args):
        return host.call("mc_state", target="options", **args)

    def keys(**args):
        return host.call("mc_state", target="keys", **args)

    def bind(mapping, key):
        return host.call("mc_act", action="bind_key", mapping=mapping, key=key)

    def set_option(option, value):
        return host.call("mc_act", action="set_option", option=option, value=value)

    before, controls = options(), keys()
    assert keys(id="key.jump")["default"] == "key.keyboard.space"
    assert keys(id="key.use")["default"] == "key.mouse.right"
    assert set(controls["unbound"]) == {k["id"] for k in controls["keys"] if k["key"] is None}
    if save:
        disk = save()
    try:
        for option in before["options"]:
            name = option["id"]
            assert options(id=name) == option
            for value in option.get("values") or (option["min"], option["max"]):
                now = set_option(name, value)
                assert now["value"] == value, now
                assert ("original" in now) == (value != option["value"]), now
                if name == "guiScale" and value:
                    assert now["effective"] == value
        original_fov = next(o for o in before["options"] if o["id"] == "fov")
        assert set_option("fov", original_fov["value"]) == original_fov
        set_option("fov", 130)
        host.refused("not_found", "mc_act", action="set_option", option="fullscreen", value=True)
        for name, value in (("gamma", 1.1), ("fov", 70.5), ("particles", "bad"), ("showSubtitles", 1)):
            host.refused("bad_request", "mc_act", action="set_option", option=name, value=value)
        for key in ("escape", "key.jump", "key.mouse.99", "key.keyboard.999", "scancode.30"):
            host.refused("bad_request", "mc_act", action="bind_key", mapping="key.jump", key=key)
        host.refused("bad_request", "mc_state", target="keys", id="key.jump", contains="jump")
        assert "key.forward" in bind("key.jump", "w")["conflicts"]
        assert {"key.jump", "key.forward"} <= set(keys()["conflicting"])
        assert bind("key.jump", "mouse.4")["key"] == "key.mouse.4"
        assert bind("key.jump", "left.shift")["key"] == "key.keyboard.left.shift"
        assert bind("key.jump", "none")["key"] is None
        assert "key.jump" in keys(contains="JUMP")["unbound"]
        assert "original" not in bind("key.jump", "default")
        assert bind("key.jump", "g")["original"] == "key.keyboard.space"
        assert bind("key.attack", "none")["original"] == "key.mouse.left"
        if save:
            assert save() == disk
            assert keys(id="key.jump")["key"] == "key.keyboard.g"
            assert options(id="fov")["value"] == 130
        assert host.call("mc_act", action="reset_keys", mapping="key.jump") == {"reset": ["key.jump"]}
        assert host.call("mc_act", action="reset_options", option="fov") == {"reset": ["fov"]}
        assert host.call("mc_act", action="reset_options", option="fov") == {"reset": []}
    finally:
        host.call("mc_act", action="reset_keys")
        host.call("mc_act", action="reset_options")
    assert options() == before
    assert keys() == controls
