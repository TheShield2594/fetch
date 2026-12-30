import { useEffect, useRef, useState } from "react";
import { Link, useSearchParams } from "react-router";
import { CheckCircle2 } from "lucide-react";
import { AcceptOnDevice, PairingCodeForm } from "../components/settings/DevicesSettings";
import { PageFrame, PageHeader } from "../components/PageFrame";

/**
 * Where a TV's QR code lands: `/pair?code=ABCD-EFGH`, the code already filled
 * in, one tap from signing that TV in.
 */
export function PairPage() {
  const [searchParams] = useSearchParams();
  const initialCode = searchParams.get("code") ?? "";
  const [pairedName, setPairedName] = useState<string | null>(null);
  const [acceptAddress, setAcceptAddress] = useState<string | undefined>();
  // The form that had focus is gone once the TV is signed in, so focus moves
  // to the sentence that says so, which a screen reader then reads out.
  const doneRef = useRef<HTMLParagraphElement>(null);
  useEffect(() => { if (pairedName) doneRef.current?.focus(); }, [pairedName]);

  return (
    <PageFrame className="space-y-6">
      <PageHeader title="Sign in a TV" className="" />
      {pairedName ? (
        <div className="space-y-3">
          <p ref={doneRef} tabIndex={-1} role="status" className="flex items-center gap-2 text-base focus:outline-none text-ink">
            <CheckCircle2 aria-hidden="true" size={20} className="text-success" />{" "}
            {acceptAddress ? "The code is confirmed." : `${pairedName} is signed in.`}
          </p>
          {acceptAddress && <AcceptOnDevice deviceName={pairedName} address={acceptAddress} />}
          <p className="text-sm text-ink-dim">
            {acceptAddress ? null : "The TV finishes on its own in a few seconds. "}You can sign it out at any time from the TV page.
          </p>
          <div className="flex flex-wrap gap-2">
            {/* On to the guided setup, which watches for it to check in (#1045). */}
            <Link to="/tv/setup?step=pair" className="btn-primary">Set it up step by step</Link>
            <Link to="/tv" className="btn-secondary">Go to TV</Link>
          </div>
        </div>
      ) : (
        <>
          <p className="max-w-prose text-sm leading-relaxed [text-wrap:pretty] text-ink-dim">
            {/* Without a code in the link there is nothing on screen to check
                yet, so the first words say what to do instead. */}
            {initialCode.trim()
              ? "Check that the code matches the one on the TV. If the TV shows four more characters, add them, then confirm."
              : "Type the code your TV shows. It's on the TV under Settings › Account › Fetch website."}{" "}
            The TV gets its own sign-in, which you can sign out at any time without affecting anything else.
          </p>
          <PairingCodeForm
            initialCode={initialCode}
            onPaired={(name, address) => {
              setPairedName(name);
              setAcceptAddress(address);
            }}
          />
        </>
      )}
    </PageFrame>
  );
}
