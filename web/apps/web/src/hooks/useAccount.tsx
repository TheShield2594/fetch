import { createContext, type ReactNode, useCallback, useContext, useEffect, useMemo, useState } from "react";
import { type Account, api } from "../api";

/**
 * Who is signed in. Asked once per tab; `refresh()` asks again.
 *
 * `isAdmin` is false until the answer arrives, so the admin-only parts of
 * Settings appear a moment late rather than flashing up for someone who isn't
 * the admin. The server refuses those changes either way. `ready` says when
 * that answer has arrived (or failed): Settings holds a named deep link on it,
 * so an admin never sees the board flash in front of their section (#1166).
 */
type AccountContextValue = {
  account: Account | null;
  isAdmin: boolean;
  ready: boolean;
  refresh: () => void;
};

const AccountContext = createContext<AccountContextValue | null>(null);

export function AccountProvider({ children }: { children: ReactNode }) {
  const [account, setAccount] = useState<Account | null>(null);
  const [isAdmin, setIsAdmin] = useState(false);
  const [ready, setReady] = useState(false);
  const [epoch, setEpoch] = useState(0);

  useEffect(() => {
    let cancelled = false;
    api
      .getMe()
      .then((me) => {
        if (cancelled) return;
        setAccount(me.account);
        setIsAdmin(me.isAdmin);
        setReady(true);
      })
      // Offline, or signed out underneath us (the client handles that 401 by
      // sending the app back to sign-in). Either way the tab has its answer.
      .catch(() => {
        if (!cancelled) setReady(true);
      });
    return () => {
      cancelled = true;
    };
  }, [epoch]);

  const refresh = useCallback(() => setEpoch((n) => n + 1), []);
  const value = useMemo(() => ({ account, isAdmin, ready, refresh }), [account, isAdmin, ready, refresh]);
  return <AccountContext.Provider value={value}>{children}</AccountContext.Provider>;
}

const SIGNED_OUT: AccountContextValue = { account: null, isAdmin: false, ready: true, refresh: () => {} };

/** Falls back to "nobody, not admin" outside a provider, which hides admin-only UI. */
export function useAccount(): AccountContextValue {
  return useContext(AccountContext) ?? SIGNED_OUT;
}
