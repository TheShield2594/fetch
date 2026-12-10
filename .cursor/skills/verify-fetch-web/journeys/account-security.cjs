// Settings › Account: change password and two-factor sign-in, on a member's own
// account (the admin's credentials stay as `signin` and the other journeys need
// them). Wrong current password refused; a change signs out the member's other
// browser; 2FA turned on with a code computed from the setup key; signing in
// then asks for a code (a wrong one refused) or a recovery code; turning it off
// with a recovery code. Secrets (key, QR, recovery codes) are masked in proof.
// Needs a seeded run and `web.cjs RUN_ID signin` (for the admin's API token only).
const crypto = require("crypto");
const MEMBER = `member_${Date.now().toString(36).slice(-6)}`;
const PASS = "member-pass-123";
const NEW_PASS = "member-newer-456";

// RFC 6238 as the API does it (lib/totp.ts): SHA-1, 6 digits, 30-second steps.
const base32 = (s) => {
  const abc = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
  let bits = "";
  for (const ch of s.replace(/[\s=]/g, "").toUpperCase()) bits += abc.indexOf(ch).toString(2).padStart(5, "0");
  return Buffer.from(bits.match(/.{8}/g).map((b) => parseInt(b, 2)));
};
const totp = (secret, step) => {
  const counter = Buffer.alloc(8);
  counter.writeBigUInt64BE(BigInt(step));
  const d = crypto.createHmac("sha1", secret).update(counter).digest();
  const o = d[d.length - 1] & 0xf;
  return String((d.readUInt32BE(o) & 0x7fffffff) % 1e6).padStart(6, "0");
};
const stepNow = () => Math.floor(Date.now() / 30000);
// A code the server hasn't seen: it refuses a step at or before the last one used.
const freshCode = async (secret, usedStep) => {
  while (stepNow() <= usedStep) await new Promise((r) => setTimeout(r, 1000));
  const step = stepNow();
  return { code: totp(secret, step), step };
};

module.exports = async ({ ctx, env, proof, api, step, expect }) => {
  const browser = ctx.browser();
  const shellOf = (p) => p.getByRole("navigation", { name: "Primary" });
  const onboard = async (p) => {
    for (let i = 0; i < 6 && !(await shellOf(p).isVisible()); i++) {
      const next = p.getByRole("button", { name: /^(Continue|Skip for now|Go on without artwork|Skip, I.ll do it later|Open my shelf|Finish later)$/ });
      const pick = p.getByRole("button", { name: MEMBER, exact: true });
      await expect(shellOf(p).or(next.first()).or(pick)).toBeVisible({ timeout: 15000 });
      if (await shellOf(p).isVisible()) break;
      await ((await pick.isVisible()) ? pick : next.first()).click();
    }
    await expect(shellOf(p)).toBeVisible();
  };
  const fresh = async () => { const c = await browser.newContext({ baseURL: env.BASE_URL, viewport: { width: 1280, height: 860 } }); return [c, await c.newPage()]; };
  const signIn = async (p, password) => {
    await p.goto("/signin");
    await p.getByRole("textbox", { name: "Username" }).fill(MEMBER);
    await p.getByRole("textbox", { name: "Password", exact: true }).fill(password);
    await p.getByRole("button", { name: "Sign in", exact: true }).click();
    // The journey signs in about ten times; /auth/login allows 10 a minute per
    // client. On "Too many tries. Try again in …", wait it out and press again.
    const tooMany = p.getByText(/^Too many tries/);
    await p.waitForTimeout(1500);
    if (await tooMany.isVisible()) {
      step("sign-in limit hit (10 a minute): waiting out the countdown");
      await expect(tooMany).toBeHidden({ timeout: 70000 });
      await p.getByRole("button", { name: "Sign in", exact: true }).click();
    }
  };
  const login = async (password) => {
    for (let i = 0; ; i++) {
      const r = await fetch(`${env.API_URL}/auth/login`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ username: MEMBER, password }) });
      if (r.status === 429 && i === 0) { await new Promise((ok) => setTimeout(ok, (Number(r.headers.get("retry-after")) || 60) * 1000 + 500)); continue; }
      return { status: r.status, body: await r.json().catch(() => ({})) };
    }
  };
  // The page snapshot records text and field values: hide every secret before a proof.
  const mask = (p) => p.evaluate(() => {
    document.querySelectorAll('[aria-label="Recovery codes"] li, code').forEach((el) => { el.textContent = "[masked]"; });
    document.querySelectorAll('[aria-label="QR code to add Fetch to an authenticator app"]').forEach((el) => { el.style.visibility = "hidden"; });
    document.querySelectorAll('input[type="password"], input[autocomplete="one-time-code"], input[inputmode="numeric"]').forEach((el) => { el.value = el.value ? "[masked]" : ""; });
  });

  // Precondition: a member account (creating one in the UI is invites.cjs).
  const inv = await api("POST", "/auth/invites", { expiresInDays: 1 });
  const reg = await fetch(`${env.API_URL}/auth/register`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ inviteCode: inv.body.invite?.code, username: MEMBER, password: PASS }) });
  if (inv.status !== 201 || reg.status >= 300) throw new Error(`precondition member: invite ${inv.status}, register ${reg.status}`);
  step(`precondition: member "${MEMBER}" via API (invite + register)`);
  const opened = [];

  try {
    step("member signs in in two browsers (A and B); A opens /settings?section=account");
    const [ca, a] = await fresh(); opened.push(ca);
    const [cb, b] = await fresh(); opened.push(cb);
    for (const p of [a, b]) { await signIn(p, PASS); await onboard(p); }
    await a.goto("/settings?section=account");
    const pw = a.getByRole("region", { name: "Change password" });
    await expect(pw.getByRole("button", { name: "Change password" })).toBeDisabled();

    // 1. Change password.
    step('Change password with a wrong "Current password": refused');
    await pw.getByRole("textbox", { name: "Current password" }).fill("not-my-password");
    await pw.getByRole("textbox", { name: "New password", exact: true }).fill(NEW_PASS);
    await pw.getByRole("textbox", { name: "Confirm new password" }).fill(NEW_PASS);
    await pw.getByRole("button", { name: "Change password" }).click();
    const pwErr = pw.getByRole("alert").filter({ hasText: /.+/ });
    await expect(pwErr).toBeVisible({ timeout: 10000 });
    step(`refused: "${(await pwErr.textContent()).trim()}"`);
    if ((await login(PASS)).status !== 200) throw new Error("the old password stopped working after a refused change");

    step('right "Current password"; "Change password"');
    await pw.getByRole("textbox", { name: "Current password" }).fill(PASS);
    await pw.getByRole("button", { name: "Change password" }).click();
    await expect(pw.getByRole("status")).toHaveText("Password changed. Your other browsers have been signed out.", { timeout: 10000 });
    await mask(a);
    await proof("password-changed", a);
    const [oldTry, newTry] = [await login(PASS), await login(NEW_PASS)];
    step(`API /auth/login: old password HTTP ${oldTry.status}, new password HTTP ${newTry.status}`);
    if (oldTry.status !== 401 || newTry.status !== 200) throw new Error("password change not in effect");

    step("browser B reloads: signed out; browser A stays signed in");
    await b.reload();
    await expect(b.getByRole("button", { name: "Sign in", exact: true })).toBeVisible({ timeout: 15000 });
    await proof("other-browser-signed-out", b);
    await a.reload();
    await expect(shellOf(a)).toBeVisible();

    // 2. Turn on two-factor sign-in.
    const tf = a.getByRole("region", { name: "Two-factor sign-in" });
    step('"Turn on two-factor sign-in" → "Current password" → "Continue": QR code and a key');
    await tf.getByRole("button", { name: "Turn on two-factor sign-in" }).click();
    await tf.getByRole("textbox", { name: "Current password" }).fill(NEW_PASS);
    await tf.getByRole("button", { name: "Continue" }).click();
    await expect(tf.getByRole("img", { name: "QR code to add Fetch to an authenticator app" })).toBeVisible({ timeout: 10000 });
    await expect(tf).toContainText(`It appears in the app as Fetch (${MEMBER}).`);
    const secret = base32(await tf.locator("code").innerText());
    let used = -1;
    const first = await freshCode(secret, used);
    step('"Code from the app" = the current code computed from the key (not recorded); "Turn on"');
    await tf.getByRole("textbox", { name: "Code from the app" }).fill(first.code);
    await mask(a);
    await proof("totp-setup", a);
    await tf.getByRole("textbox", { name: "Code from the app" }).fill(first.code);
    await tf.getByRole("button", { name: "Turn on" }).click();
    used = first.step;
    const codesList = tf.getByRole("list", { name: "Recovery codes" });
    await expect(codesList.getByRole("listitem")).toHaveCount(10, { timeout: 10000 });
    const recovery = (await codesList.getByRole("listitem").allInnerTexts()).map((s) => s.trim());
    step(`"Save your recovery codes": ${recovery.length} codes (not recorded)`);
    await mask(a);
    await proof("recovery-codes", a);
    await tf.getByRole("button", { name: "I've saved them" }).click();
    await expect(tf).toContainText("On. Signing in asks for a code from your authenticator app.");
    await expect(tf).toContainText("10 recovery codes left.");
    await proof("totp-on", a);
    const challenged = await login(NEW_PASS);
    step(`API /auth/login with the password alone: HTTP ${challenged.status}, totpRequired ${challenged.body.totpRequired}`);
    if (!challenged.body.totpRequired || challenged.body.account) throw new Error("password alone still signs in");

    // 3. Sign in with a code.
    step('browser C: /signin → "Enter your code"; "000000" refused; then the next fresh code');
    const [cc, c] = await fresh(); opened.push(cc);
    await signIn(c, NEW_PASS);
    await expect(c.getByRole("heading", { level: 1, name: "Enter your code" })).toBeVisible({ timeout: 15000 });
    const codeBox = c.getByRole("textbox", { name: "Code", exact: true });
    await codeBox.fill("000000");
    await c.getByRole("button", { name: /^Sign in/ }).click();
    await expect(codeBox).toHaveAttribute("aria-invalid", "true", { timeout: 10000 });
    step(`refused: "${(await c.locator('[id$="-error"]').first().innerText()).trim()}"`);
    await proof("wrong-code", c);
    const second = await freshCode(secret, used);
    await codeBox.fill(second.code);
    await c.getByRole("button", { name: /^Sign in/ }).click();
    used = second.step;
    await onboard(c);
    await proof("signed-in-with-code", c);

    // 4. Sign in with a recovery code.
    step('browser D: /signin → "Lost your phone? Use a recovery code" → a recovery code (not recorded)');
    const [cd, d] = await fresh(); opened.push(cd);
    await signIn(d, NEW_PASS);
    await d.getByRole("button", { name: "Lost your phone? Use a recovery code" }).click();
    await expect(d.getByRole("heading", { level: 1, name: "Use a recovery code" })).toBeVisible();
    await d.getByRole("textbox", { name: "Recovery code" }).fill(recovery[0]);
    await d.getByRole("button", { name: /^Sign in/ }).click();
    await onboard(d);
    await a.goto("/settings?section=account");
    await expect(tf).toContainText("9 recovery codes left.", { timeout: 10000 });
    step('browser A: "9 recovery codes left."');

    // 5. Turn it off with a recovery code.
    step('"Turn off" → alertdialog "Turn off two-factor sign-in?": password, "Use a recovery code instead", another recovery code → "Turn off"');
    await tf.getByRole("button", { name: "Turn off", exact: true }).click();
    const off = tf.getByRole("alertdialog", { name: "Turn off two-factor sign-in?" });
    await off.getByRole("textbox", { name: "Current password" }).fill(NEW_PASS);
    await off.getByRole("button", { name: "Use a recovery code instead" }).click();
    await off.getByRole("textbox", { name: "Recovery code" }).fill(recovery[1]);
    await mask(a);
    await proof("turn-off-review", a);
    await off.getByRole("textbox", { name: "Current password" }).fill(NEW_PASS);
    await off.getByRole("textbox", { name: "Recovery code" }).fill(recovery[1]);
    await off.getByRole("button", { name: "Turn off", exact: true }).click();
    await expect(tf.getByRole("status")).toHaveText("Two-factor sign-in is off.", { timeout: 10000 });
    await expect(tf.getByRole("button", { name: "Turn on two-factor sign-in" })).toBeVisible();
    await proof("totp-off", a);
    const plain = await login(NEW_PASS);
    step(`API /auth/login with the password alone: HTTP ${plain.status}, totpRequired ${plain.body.totpRequired ?? false}`);
    if (plain.status !== 200 || plain.body.totpRequired) throw new Error("two-factor still asked for after turning it off");
  } finally {
    for (const c of opened) await c.close().catch(() => {});
    const id = (await api("GET", "/auth/accounts")).body.accounts.find((x) => x.username === MEMBER)?.id;
    const del = id ? await api("DELETE", `/auth/accounts/${id}`) : { status: "no account" };
    step(`cleanup: DELETE /auth/accounts/<${MEMBER}>: HTTP ${del.status}`);
  }
};
