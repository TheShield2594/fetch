import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { ConfirmReview } from "./ConfirmReview";

describe("ConfirmReview", () => {
  it("backs out on Escape, from its default focus on Cancel", async () => {
    const onCancel = vi.fn();
    const onConfirm = vi.fn();
    render(<ConfirmReview label="Clear history?" message="Clear it?" confirmLabel="Clear" onConfirm={onConfirm} onCancel={onCancel} />);
    expect(screen.getByRole("button", { name: "Cancel" })).toHaveFocus();
    await userEvent.keyboard("{Escape}");
    expect(onCancel).toHaveBeenCalledTimes(1);
    expect(onConfirm).not.toHaveBeenCalled();
  });
});
