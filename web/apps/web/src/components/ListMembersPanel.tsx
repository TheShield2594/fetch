import { useEffect, useId, useState } from "react";
import { Users } from "lucide-react";
import type { CatalogList, ListMemberRole, ListMembersResponse } from "../api";
import { listMembersApi } from "../api/listMembers";
import type { ShowToast } from "../hooks/useToast";
import { userMessage } from "../utils/userMessage";
import { SectionError } from "./SectionError";
import { SelectField } from "./SelectField";

type Choice = ListMemberRole | "none";

const CHOICES: { value: Choice; label: string }[] = [
  { value: "none", label: "Not shared" },
  { value: "view", label: "Can view" },
  { value: "edit", label: "Can edit" },
];

/**
 * "Share with profiles" (#1016): the owner's custom list shared with the other
 * profiles in the account, each to view it or to edit its titles. Only the
 * owner sees this, and only on a custom list of a non-kids profile; the page
 * decides that. Kids profiles are never offered, and the server refuses them.
 * Draws nothing when there is no other profile to share with.
 */
export function ListMembersPanel({ list, onMessage }: { list: CatalogList; onMessage: ShowToast }) {
  const [data, setData] = useState<ListMembersResponse | null>(null);
  const [failed, setFailed] = useState(false);
  // Bumped by Retry, so the same list's request runs again.
  const [attempt, setAttempt] = useState(0);
  const [busy, setBusy] = useState<string | null>(null);
  const headingId = useId();

  useEffect(() => {
    const controller = new AbortController();
    listMembersApi
      .getListMembers(list.id, controller.signal)
      .then((loaded) => {
        if (!controller.signal.aborted) setData(loaded);
      })
      .catch(() => {
        // A failed read isn't "no one to share with": say so and offer a
        // retry, rather than hiding the section as if there were nobody.
        if (!controller.signal.aborted) setFailed(true);
      });
    return () => controller.abort();
  }, [list.id, attempt]);

  if (failed && !data) {
    return (
      <SectionError
        message="Couldn't load who this list is shared with."
        onRetry={() => {
          setFailed(false);
          setAttempt((n) => n + 1);
        }}
      />
    );
  }

  if (!data || data.members.length + data.available.length === 0) return null;

  const rows = [
    ...data.members.map((member) => ({ profileId: member.profileId, name: member.name, choice: member.role as Choice })),
    ...data.available.map((other) => ({ profileId: other.profileId, name: other.name, choice: "none" as Choice })),
  ];

  const change = async (profileId: string, name: string, next: Choice) => {
    setBusy(profileId);
    try {
      if (next === "none") {
        await listMembersApi.removeListMember(list.id, profileId);
        setData((current) =>
          current && {
            members: current.members.filter((member) => member.profileId !== profileId),
            available: [...current.available, { profileId, name }],
          }
        );
        onMessage(`Stopped sharing with ${name}`, "success");
      } else {
        const { member } = await listMembersApi.setListMember(list.id, profileId, next);
        setData((current) =>
          current && {
            members: current.members.some((m) => m.profileId === profileId)
              ? current.members.map((m) => (m.profileId === profileId ? member : m))
              : [...current.members, member],
            available: current.available.filter((other) => other.profileId !== profileId),
          }
        );
        onMessage(`${name} can ${next === "edit" ? "edit" : "view"} this list`, "success");
      }
    } catch (err) {
      onMessage(userMessage(err, "Couldn't change sharing"), "error");
    } finally {
      setBusy(null);
    }
  };

  return (
    <section
      className="space-y-3 rounded-xl border p-4 text-sm"
      style={{ borderColor: "var(--border)", background: "var(--bg-1)", color: "var(--text-dim)" }}
      aria-labelledby={headingId}
    >
      <h3 id={headingId} className="flex items-center gap-2 font-medium" style={{ color: "var(--text)" }}>
        <Users className="h-4 w-4" /> Share with profiles
      </h3>
      <p>
        Other profiles on this account see it under “Shared with you”. Editors can add, remove and arrange titles; only
        you can rename or delete it.
      </p>
      <ul className="space-y-2">
        {rows.map((row) => (
          <li key={row.profileId} className="flex items-center gap-3">
            <span className="min-w-0 flex-1 truncate" style={{ color: "var(--text)" }}>{row.name}</span>
            <SelectField
              aria-label={`Sharing with ${row.name}`}
              value={row.choice}
              disabled={busy !== null}
              onChange={(event) => void change(row.profileId, row.name, event.target.value as Choice)}
              wrapperClassName="flex-none"
              className="rounded-full py-1.5 pl-3 pr-8 text-sm"
            >
              {CHOICES.map((choice) => (
                <option key={choice.value} value={choice.value}>{choice.label}</option>
              ))}
            </SelectField>
          </li>
        ))}
      </ul>
    </section>
  );
}
