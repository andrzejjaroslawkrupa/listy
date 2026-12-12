"""To-do platform for Listy, via the listy-web API (listy-web.py)."""
from __future__ import annotations

import datetime
import hashlib
import logging
from datetime import timedelta

import aiohttp
import voluptuous as vol

from homeassistant.components.todo import (
    PLATFORM_SCHEMA as TODO_PLATFORM_SCHEMA,
    TodoItem,
    TodoItemStatus,
    TodoListEntity,
    TodoListEntityFeature,
)
from homeassistant.core import HomeAssistant, callback
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers import config_validation as cv
from homeassistant.helpers import entity_registry as er
from homeassistant.helpers.aiohttp_client import async_get_clientsession
from homeassistant.helpers.update_coordinator import CoordinatorEntity, DataUpdateCoordinator, UpdateFailed

_LOGGER = logging.getLogger(__name__)
SCAN_INTERVAL = timedelta(seconds=30)

PLATFORM_SCHEMA = TODO_PLATFORM_SCHEMA.extend({vol.Required("url"): cv.url})


def _uid(raw: str, n: int) -> str:
    """Stable id from the item's text (+ how many identical items came before it)."""
    return hashlib.sha1(f"{raw}#{n}".encode()).hexdigest()[:16]


class TodoApi:
    def __init__(self, hass: HomeAssistant, url: str) -> None:
        self._session = async_get_clientsession(hass)
        self._url = url.rstrip("/")

    async def lists(self) -> list[dict]:
        async with self._session.get(f"{self._url}/api/lists", timeout=aiohttp.ClientTimeout(total=10)) as r:
            r.raise_for_status()
            return await r.json()

    async def post(self, list_id: str, action: str, body: dict) -> None:
        async with self._session.post(
            f"{self._url}/api/{list_id}/{action}", json=body,
            headers={"X-Todo": "1"}, timeout=aiohttp.ClientTimeout(total=10),
        ) as r:
            if r.status == 409:
                raise HomeAssistantError("The list changed in the meantime; try again")
            if r.status != 200:
                raise HomeAssistantError(f"listy-web {action} failed: HTTP {r.status} {await r.text()}")


async def async_setup_platform(hass: HomeAssistant, config, async_add_entities, discovery_info=None) -> None:
    api = TodoApi(hass, config["url"])

    async def fetch() -> dict[str, dict]:
        try:
            # notes (plain text) aren't to-do lists
            return {lst["id"]: lst for lst in await api.lists() if lst.get("type") != "note"}
        except Exception as err:  # noqa: BLE001
            raise UpdateFailed(f"listy-web unreachable: {err}") from err

    coordinator = DataUpdateCoordinator(
        hass, _LOGGER, name="listy", update_method=fetch, update_interval=SCAN_INTERVAL
    )
    await coordinator.async_refresh()
    if not coordinator.data:
        raise HomeAssistantError("listy: listy-web not reachable at setup")
    entities = [ListyList(coordinator, api, lid) for lid in coordinator.data]
    _take_over_old_entities(hass, entities)
    async_add_entities(entities)


def _take_over_old_entities(hass: HomeAssistant, entities: list[ListyList]) -> None:
    """This integration used to be called desktop_todo. Its registry entries would keep the entity ids
    (e.g. todo.personal_projects) and the new entities would get a "_2" suffix, so remove the old entries
    and reuse their entity ids: dashboards and automations keep working."""
    reg = er.async_get(hass)
    for entity in entities:
        old = reg.async_get_entity_id("todo", "desktop_todo", f"desktop_todo_{entity.list_id}")
        if old:
            reg.async_remove(old)
            entity.entity_id = old
            _LOGGER.info("took over %s from the old desktop_todo integration", old)


def _span(n: int, unit: str, lang: str) -> str:
    """"6 weeks" / "6 tygodni" (Polish has three plural forms)."""
    if lang == "pl":
        one, few, many = ("tydzień", "tygodnie", "tygodni") if unit == "w" else ("dzień", "dni", "dni")
        form = one if n == 1 else few if n % 10 in (2, 3, 4) and n % 100 not in (12, 13, 14) else many
        return f"{n} {form}"
    word = "week" if unit == "w" else "day"
    return f"{n} {word}" if n == 1 else f"{n} {word}s"


def _start_line(t: dict, lang: str) -> str | None:
    """Item description: "start 10.10.2026 · +6 weeks", in Home Assistant's language (English unless Polish)."""
    lang = (lang or "en")[:2].lower()
    if t.get("start"):
        start = ".".join(reversed(t["start"].split("-")))
        return f"start {start} · +{_span(int(t['spanN']), t['spanUnit'], lang)}"
    if t.get("startText"):  # server older than the neutral fields
        return f"start {t['startText']} · +{t['span']}"
    return None


class ListyList(CoordinatorEntity, TodoListEntity):
    _attr_supported_features = (
        TodoListEntityFeature.CREATE_TODO_ITEM
        | TodoListEntityFeature.UPDATE_TODO_ITEM
        | TodoListEntityFeature.DELETE_TODO_ITEM
    )

    def __init__(self, coordinator: DataUpdateCoordinator, api: TodoApi, list_id: str) -> None:
        super().__init__(coordinator)
        self._api = api
        self._list_id = list_id
        self.list_id = list_id
        self._attr_unique_id = f"listy_{list_id}"
        self._attr_name = coordinator.data[list_id]["title"]
        self._raw: dict[str, tuple[int, str, str]] = {}  # uid -> (line, raw text, display text)
        self._update_items()

    def _tasks(self) -> list[dict]:
        lst = (self.coordinator.data or {}).get(self._list_id, {})
        return [i for i in lst.get("items", []) if i.get("kind") == "task"]

    def _update_items(self) -> None:
        seen: dict[str, int] = {}
        items, raw = [], {}
        for t in self._tasks():
            r = t.get("raw", t["text"])
            uid = _uid(r, seen.get(r, 0))
            seen[r] = seen.get(r, 0) + 1
            raw[uid] = (t["line"], r, t["text"])
            due = datetime.date.fromisoformat(t["due"]) if t.get("due") else None
            desc = _start_line(t, self.coordinator.hass.config.language)
            items.append(TodoItem(
                uid=uid, summary=t["text"], due=due, description=desc,
                status=TodoItemStatus.COMPLETED if t["done"] else TodoItemStatus.NEEDS_ACTION,
            ))
        self._raw = raw
        self._attr_todo_items = items

    @callback
    def _handle_coordinator_update(self) -> None:
        self._update_items()
        super()._handle_coordinator_update()

    async def _fresh(self, uid: str) -> tuple[int, str, str]:
        """Current (line, raw, text) of an item, from a fresh read of the list."""
        await self.coordinator.async_refresh()
        self._update_items()
        if uid not in self._raw:
            raise HomeAssistantError("That item is no longer on the list")
        return self._raw[uid]

    async def async_create_todo_item(self, item: TodoItem) -> None:
        await self._api.post(self._list_id, "add", {"text": item.summary or ""})
        await self.coordinator.async_request_refresh()

    async def async_update_todo_item(self, item: TodoItem) -> None:
        line, raw, text = await self._fresh(item.uid)
        current = next(i for i in self._attr_todo_items if i.uid == item.uid)
        if item.summary is not None and item.summary.strip() and item.summary.strip() != text:
            new = item.summary.strip()
            if "@" not in new:  # keep the date part (e.g. " @10.10.2026+6w") when only the name changes
                new += raw[len(text):]
            await self._api.post(self._list_id, "edit", {"line": line, "text": raw, "new": new})
            raw = " ".join(new.split())  # same line, new text (what the server wrote)
        if item.status is not None and item.status != current.status:
            await self._api.post(self._list_id, "toggle", {"line": line, "text": raw})
        await self.coordinator.async_request_refresh()

    async def async_delete_todo_items(self, uids: list[str]) -> None:
        for uid in uids:  # one at a time: line numbers shift after each delete
            line, raw, _ = await self._fresh(uid)
            await self._api.post(self._list_id, "delete", {"line": line, "text": raw})
        await self.coordinator.async_request_refresh()
