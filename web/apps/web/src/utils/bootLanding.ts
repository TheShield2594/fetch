/*
 * The front page's static first screen (#boot-landing in index.html), painted
 * from the HTML for a signed-out visitor before the app's JavaScript arrives.
 *
 * Whoever renders next clears it: the live front page as it mounts, in the
 * same frame it appears, or the app as soon as it knows it is showing
 * something else. Safe to call any number of times.
 */
export function clearBootLanding(): void {
  document.documentElement.classList.remove("boot-landing");
  document.getElementById("boot-landing")?.remove();
}
