"""Read and write regressions. Run against a fresh disposable flat client."""


def check(host):
    def state(target, **args):
        return host.call("mc_state", target=target, **args)

    def world(action, **args):
        return host.call("mc_world", action=action, **args)

    def wait(kind, **args):
        return host.call("mc_wait", **{"for": kind}, **args)

    stone = state("registry", registry="block", id="minecraft:stone")
    assert stone["raw_id"] == 1 and "minecraft:mineable_by_pickaxe" in stone["tags"], stone
    tag = state("tag", registry="block", id="minecraft:mineable_by_pickaxe")
    assert stone["id"] in tag["ids"], tag
    assert state("registry", registry="entity_type", id="minecraft:pig")["raw_id"] >= 0
    host.refused("not_found", "mc_state", target="registry", registry="item", id="minecraft:missing_item")
    remote = [2048, 7, 2]
    for target in ("block", "environment", "inventory", "nbt"):
        host.refused("not_loaded", "mc_state", target=target, pos=remote)
    host.refused("not_loaded", "mc_world", action="setblock", pos=remote, block="stone")
    host.refused("not_loaded", "mc_wait", **{"for": "until", "command": "if block 2048 7 2 air", "ticks": 1})
    region = state("region", pos=remote, to=[2048, 7, 3])
    assert region["unloaded"] == 2 and region["blocks"] == [-1, -1] and not region["palette"], region
    local = [1, 7, 3]
    block = "minecraft:stone[metadata=7]"
    world("teleport", to=[0.5, 7, 0.5])
    wait("frames", frames=35)
    try:
        assert world("setblock", pos=local, block=block)["changed"]
        assert not world("setblock", pos=local, block=block)["changed"]
        assert wait("block", pos=local, block=block, timeout_ms=2000)["metadata"] == 7
        assert wait("until", command=f"if block 1 7 3 {block}", ticks=1)["result"] == 1
        assert world("command", command="if block 1 7 3 stone[metadata=6]")["result"] == 0
        region = state("region", pos=local, to=[0, 7, 3])
        assert region["palette"][region["blocks"][1]] == stone["id"] + "[metadata=7]", region
    finally:
        world("setblock", pos=local, block="air")
