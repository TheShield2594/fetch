import { isIPv4, isIPv6 } from "node:net";

/** The eight groups of an IPv6 address, or null when it isn't one. */
const ipv6Groups = (address: string): number[] | null => {
  // URL parsing writes every spelling of an address one way, an embedded
  // dotted IPv4 part included, which leaves only `::` to expand.
  const canonical = new URL(`http://[${address}]/`).hostname.slice(1, -1);
  const [head = "", tail] = canonical.split("::");
  const parse = (part: string) => (part ? part.split(":").map((group) => parseInt(group, 16)) : []);
  const left = parse(head);
  if (tail === undefined) return left.length === 8 ? left : null;
  const right = parse(tail);
  return [...left, ...Array<number>(Math.max(0, 8 - left.length - right.length)).fill(0), ...right];
};

/**
 * What a client address counts as when guesses or requests are counted per
 * address. One IPv6 connection holds a whole /64, 2^64 addresses it can pick
 * from freely, so counting each address on its own let one guesser start over
 * as often as they liked. IPv6 counts as its /64, and an IPv4 address written
 * as IPv6 (`::ffff:192.0.2.1`) as the IPv4 address it is.
 */
export const addressKey = (ip: string): string => {
  const address = ip.split("%", 1)[0] ?? ip;
  if (isIPv4(address) || !isIPv6(address)) return ip;
  const groups = ipv6Groups(address);
  if (!groups) return ip;
  if (groups.slice(0, 5).every((group) => group === 0) && groups[5] === 0xffff) {
    const [high = 0, low = 0] = groups.slice(6);
    return [high >> 8, high & 0xff, low >> 8, low & 0xff].join(".");
  }
  return `${groups.slice(0, 4).map((group) => group.toString(16)).join(":")}::/64`;
};
