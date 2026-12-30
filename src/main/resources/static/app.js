const el = (id) => document.getElementById(id),
  uuid = () => crypto.randomUUID();
const money = (amount) =>
  new Intl.NumberFormat("en-IN", { style: "currency", currency: "INR" }).format(
    amount / 100,
  );
let session,
  accounts = [],
  mode = "Transfer",
  timer,
  uncertain;
for (let i = 0; i < 36; i++) {
  const path = document.createElementNS("http://www.w3.org/2000/svg", "path");
  path.setAttribute(
    "d",
    "M 245 " +
      (320 + i * 4) +
      " C 480 " +
      (175 - i * 6) +
      " 460 " +
      (355 - i * 7) +
      " 700 " +
      (60 - i * 6),
  );
  path.setAttribute("stroke", "#b5fa983f");
  path.setAttribute("fill", "none");
  el("waves").append(path);
}
function toast(message) {
  clearTimeout(timer);
  el("message").textContent = message;
  el("message").hidden = false;
  timer = setTimeout(() => (el("message").hidden = true), 5500);
}
async function api(
  path,
  body,
  method = body ? "POST" : "GET",
  key,
  retry = true,
) {
  const headers = { "Content-Type": "application/json" };
  if (session && !path.startsWith("auth/"))
    headers.Authorization = "Bearer " + session.accessToken;
  if (key) headers["Idempotency-Key"] = key;
  const response = await fetch("/api/" + path, {
    headers,
    method,
    body: JSON.stringify(body),
  });
  if (
    response.status === 401 &&
    session &&
    retry &&
    !path.startsWith("auth/")
  ) {
    session = await api("auth/refresh", { refreshToken: session.refreshToken });
    return api(path, body, method, key, false);
  }
  if (response.status === 204) return;
  const result = await response.json().catch(() => null);
  if (!response.ok)
    throw Object.assign(
      new Error(
        result?.detail || result?.error || "Check your details and try again",
      ),
      { status: response.status },
    );
  return result;
}
function bind(id, event, action) {
  el(id).addEventListener(event, async (e) => {
    e.preventDefault();
    const button = e.submitter || e.target;
    button.disabled = true;
    try {
      await action(e);
    } catch (err) {
      toast(err.message);
    } finally {
      button.disabled = false;
    }
  });
}
async function enter(credentials, demo = false) {
  session = await api("auth/" + credentials.action, credentials.body);
  if (demo) {
    const a = await api("accounts", { label: "Everyday" }),
      b = await api("accounts", { label: "Travel fund" });
    for (const [id, amount] of [
      [a.id, 5000000],
      [b.id, 750000],
    ])
      await api("accounts/" + id + "/deposits", { amount }, "POST", uuid());
    await api(
      "transfers",
      { source: a.id, destination: b.id, amount: 350000 },
      "POST",
      uuid(),
    );
    await api(
      "accounts/" + a.id + "/withdrawals",
      { amount: 125000 },
      "POST",
      uuid(),
    );
  }
  el("welcome").hidden = true;
  el("bank").hidden = el("logout").hidden = false;
  await load();
}
bind("demo", "click", () =>
  enter(
    {
      action: "register",
      body: { email: uuid() + "@example.org", password: uuid() },
    },
    true,
  ),
);
bind("auth", "submit", (e) =>
  enter({
    action: e.submitter.value,
    body: { email: el("email").value, password: el("password").value },
  }),
);
bind("logout", "click", async () => {
  try {
    await api("auth/logout", { refreshToken: session.refreshToken });
  } finally {
    location.reload();
  }
});
const active = () => el("account").value;
async function load(id = active()) {
  accounts = await api("accounts");
  if (!accounts.length)
    accounts = [await api("accounts", { label: "Everyday" })];
  el("account").replaceChildren(
    ...accounts.map((a) => new Option(a.label, a.id)),
  );
  if (accounts.some((a) => a.id === id)) el("account").value = id;
  const a = accounts.find((a) => a.id === active());
  el("status").textContent = a.state;
  el("number").textContent = a.id;
  el("balance").textContent = money(a.balance);
  el("freeze").textContent =
    a.state === "OPEN" ? "Freeze account" : "Unfreeze account";
  el("freeze").hidden = a.state === "CLOSED";
  el("recipient").replaceChildren(
    ...accounts
      .filter((b) => b.id !== a.id && b.state === "OPEN")
      .map((b) => new Option(b.label, b.id)),
    new Option("Another account…", ""),
  );
  target();
  const list = await api("accounts/" + a.id + "/payments");
  if (active() !== a.id) return;
  el("items").replaceChildren();
  if (!list.length) el("items").textContent = "Make a deposit to get started.";
  for (const p of list) {
    const credit = p.destination === a.id,
      other = accounts.find(
        (b) => b.id === (credit ? p.source : p.destination),
      );
    const row = document.createElement("button");
    row.className = "entry";
    const label = document.createElement("span"),
      date = document.createElement("span"),
      arrow = document.createElement("i"),
      amt = document.createElement("b");
    arrow.textContent = credit ? "↙" : "↗";
    label.textContent =
      p.kind === "TRANSFER"
        ? (credit ? "From " : "To ") + (other?.label || "external account")
        : p.kind[0] + p.kind.slice(1).toLowerCase();
    date.textContent = new Date(p.created).toLocaleString("en-GB", {
      dateStyle: "medium",
      timeStyle: "short",
    });
    label.append(date);
    amt.textContent = (credit ? "+" : "−") + money(p.amount);
    if (credit) amt.className = arrow.className = "plus";
    row.append(arrow, label, amt);
    el("items").append(row);
    row.onclick = async () => {
      try {
        el("receipt").textContent = JSON.stringify(
          await api("payments/" + p.id),
          null,
          2,
        );
        el("details").showModal();
      } catch (e) {
        toast(e.message);
      }
    };
  }
}
function target() {
  el("target").hidden = mode !== "Transfer";
  el("external").hidden = mode !== "Transfer" || !!el("recipient").value;
  el("external").required = !el("external").hidden;
  el("send").textContent = mode + " funds →";
}
el("recipient").onchange = target;
for (const tab of el("tabs").children)
  tab.onclick = () => {
    document.querySelector(".selected").classList.remove("selected");
    tab.classList.add("selected");
    mode = tab.textContent;
    target();
  };
bind("account", "change", () => load());
bind("new", "click", async () => {
  const label = prompt("Account name");
  if (label?.trim()) await load((await api("accounts", { label })).id);
});
bind("refresh", "click", () => load());
bind("freeze", "click", async () => {
  await api(
    "accounts/" + active(),
    { state: el("status").textContent === "OPEN" ? "FROZEN" : "OPEN" },
    "PATCH",
  );
  await load();
});
bind("copy", "click", async () => {
  await navigator.clipboard.writeText(active());
  toast("Account ID copied");
});
bind("payment", "submit", async () => {
  const amount = Math.round(Number(el("amount").value) * 100);
  if (amount < 1 || amount > 100000000)
    throw new Error("Enter ₹0.01 to ₹10,00,000");
  const path =
    mode === "Transfer"
      ? "transfers"
      : "accounts/" +
        active() +
        (mode === "Deposit" ? "/deposits" : "/withdrawals");
  const data =
    mode === "Transfer"
      ? {
          source: active(),
          destination: el("recipient").value || el("external").value.trim(),
          amount,
        }
      : { amount };
  const signature = JSON.stringify([path, data]);
  if (!uncertain || uncertain.signature !== signature)
    uncertain = { signature, key: uuid() };
  const request = uncertain;
  try {
    await api(path, data, "POST", request.key);
  } catch (e) {
    if (e.status && e.status < 500) uncertain = null;
    else
      throw new Error(
        "Result unknown. Retry unchanged or check request " + request.key,
      );
    throw e;
  }
  uncertain = null;
  el("amount").value = "";
  toast("Payment recorded");
  await load();
});
