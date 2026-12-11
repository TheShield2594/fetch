// Settings › "Calendar feed": a profile's iCalendar feed address. Turn it on
// → an address that answers text/calendar with no sign-in; "Replace address"
// → a new one, the old one refused; "Turn off" → refused too, and the button
// is back. The address holds a secret key: never printed, and blanked before
// every proof. The feed's events come from TMDB air dates, so offline it is an
// empty calendar.
// Needs a seeded run and `web.cjs RUN_ID signin` (the admin).
module.exports = async ({ page, must, tidy, proof, step, expect }) => {
  const state = async () => (await must("GET", "/calendar/feed")).body;
  if ((await state())?.path) throw new Error("precondition: the calendar feed is already on");
  const shot = async (name) => {
    await page.evaluate(() => document.querySelectorAll("input").forEach((el) => { if (/calendar\.ics/.test(el.value)) el.value = "[masked]/calendar.ics"; }));
    await proof(name);
  };
  // The feed is read with no sign-in, as a calendar app would.
  const read = async (url) => {
    const r = await fetch(url);
    const t = await r.text();
    return { status: r.status, type: r.headers.get("content-type"), head: t.slice(0, 15), events: (t.match(/BEGIN:VEVENT/g) ?? []).length };
  };

  try {
    await page.goto("/settings?section=calendar-feed");
    const r = page.getByRole("region", { name: "Calendar feed" });
    await expect(r.getByRole("button", { name: "Turn on the calendar feed" })).toBeVisible();
    await proof("before");
    await r.getByRole("button", { name: "Turn on the calendar feed" }).click();
    const box = r.getByRole("textbox", { name: "Calendar feed address" });
    await expect(box).toHaveValue(/\/calendar\/feed\/.+\/calendar\.ics$/);
    const url1 = await box.inputValue();
    const f1 = await read(url1);
    step(`Settings › "Calendar feed" → "Turn on the calendar feed": "Calendar feed address" shows …/calendar/feed/<profile>/<key>/calendar.ics (masked); read signed out → HTTP ${f1.status}, ${f1.type}, starts "${f1.head}", ${f1.events} events`);
    if (f1.status !== 200 || !/text\/calendar/.test(f1.type ?? "") || !f1.head.startsWith("BEGIN:VCALENDAR")) throw new Error("the feed address doesn't serve a calendar");
    await expect(r.getByRole("button", { name: "Copy calendar feed address" })).toBeVisible();
    await shot("on");

    await r.getByRole("button", { name: "Replace address" }).click();
    const c1 = r.getByRole("group", { name: "Replace the calendar feed address?" }).or(r.getByRole("alertdialog", { name: "Replace the calendar feed address?" }));
    await expect(c1).toBeVisible();
    await shot("replace-confirm");
    await c1.getByRole("button", { name: "Replace address" }).click();
    // A real address again (the masked value doesn't match), and not the old one.
    await expect(box).toHaveValue(/\/calendar\/feed\/.+\/calendar\.ics$/);
    await expect(box).not.toHaveValue(url1);
    const url2 = await box.inputValue();
    const old = await read(url1);
    const f2 = await read(url2);
    step(`"Replace address" → confirm "Replace the calendar feed address?" → "Replace address": a new address (differs: ${url1 !== url2}); the old one → HTTP ${old.status}, the new one → HTTP ${f2.status}`);
    if (old.status !== 404 || f2.status !== 200) throw new Error("Replace didn't retire the old address");
    await shot("replaced");

    await r.getByRole("button", { name: "Turn off" }).click();
    const c2 = r.getByRole("group", { name: "Turn off the calendar feed?" }).or(r.getByRole("alertdialog", { name: "Turn off the calendar feed?" }));
    await expect(c2).toBeVisible();
    await shot("turn-off-confirm");
    await c2.getByRole("button", { name: "Turn off" }).click();
    await expect(r.getByRole("button", { name: "Turn on the calendar feed" })).toBeVisible();
    const off = await read(url2);
    step(`"Turn off" → confirm "Turn off the calendar feed?" → "Turn off": the button "Turn on the calendar feed" is back; the last address → HTTP ${off.status}; API ${JSON.stringify(await state()).replace(/"path":"[^"]+"/, '"path":"<masked>"')}`);
    if (off.status !== 404) throw new Error("the feed still answers after Turn off");
    await shot("off");
  } catch (e) {
    await page.evaluate(() => document.querySelectorAll("input").forEach((el) => { if (/calendar\.ics/.test(el.value)) el.value = "[masked]"; })).catch(() => {});
    throw e;
  } finally {
    await tidy("calendar feed", async () => {
      if ((await state())?.path) { await must("DELETE", "/calendar/feed"); return "DELETE /calendar/feed"; }
    });
  }
};
