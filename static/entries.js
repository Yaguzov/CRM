"use strict";

for (const container of document.querySelectorAll("[data-entry-list]")) {
  const button = container.querySelector("[data-entry-add]");
  const entries = Array.from(container.querySelectorAll("[data-entry]"));
  if (!button || entries.length < 2 || container.querySelector(".errorlist")) continue;
  const hasValue = entry => Array.from(entry.querySelectorAll("select, input:not([type=hidden])"))
    .some(input => input.type === "checkbox" ? input.checked : input.value !== "");
  entries.slice(1).filter(entry => !hasValue(entry)).forEach(entry => { entry.hidden = true; });
  const update = () => { button.hidden = !entries.some(entry => entry.hidden); };
  button.addEventListener("click", () => {
    const entry = entries.find(item => item.hidden);
    if (!entry) return;
    entry.hidden = false;
    const input = entry.querySelector("select, input:not([type=hidden])");
    if (input) input.focus();
    update();
  });
  update();
}
