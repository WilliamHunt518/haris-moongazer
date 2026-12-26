#pragma once

#include "CoreMinimal.h"
#include "InputCoreTypes.h"

class ACompanion;
class APlayerController;

/**
 * Flying a vehicle by hand from the window itself, with the keys, the mouse or a gamepad. It asks HARIS the same as the flying
 * page of the browser does (docs/hand-flight.md, server/web/app/flight/flight.js), with nearly the same keys, so HARIS moves
 * the vehicle and wants its camera just as it would for the page. HARIS lets one person fly at a time.
 */
class FFlying : public TSharedFromThis<FFlying>
{
public:
	/** What HARIS last said of the vehicle. */
	struct FReply
	{
		double Speed = 0, Height = 0, Heading = 0, Battery = 0;
		FString Aircraft;
		int32 Wingmen = 0;
	};

	explicit FFlying(ACompanion* InCompanion);

	void Take(const FString& Which);
	void HandBack();

	/** Every frame. bHands: whether the keys are for the vehicle now. bOver: whether the mouse is on the large picture, which it turns. */
	void Tick(APlayerController& Player, bool bHands, bool bOver);

	const FString& Id() const { return Vehicle; }
	bool IsFlying() const { return !Token.IsEmpty(); }
	bool IsLost() const { return bLost; }
	const FReply& Reply() const { return Last; }
	/** Something to tell, for some seconds, or nothing. */
	FString Note() const;
	/** The keys, in two lines. */
	TArray<FString> Help() const;
	FString Banner() const;

private:
	struct FLook { double Tilt = 25, Pan = 0, Zoom = 1; };
	struct FSticks
	{
		double Forward = 0, Right = 0, Climb = 0, Turn = 0;
		bool operator==(const FSticks& O) const { return FMath::IsNearlyEqual(Forward, O.Forward, 0.02) && FMath::IsNearlyEqual(Right, O.Right, 0.02) && FMath::IsNearlyEqual(Climb, O.Climb, 0.02) && FMath::IsNearlyEqual(Turn, O.Turn, 0.02); }
	};

	void Send(const FSticks& Sticks);
	void SetWing(int32 Many, int32 Where);
	void Turn(double Right, double Down);
	void Over();
	void Tell(const FString& Text);
	bool IsDriven() const { return Last.Aircraft == TEXT("boat") || Last.Aircraft == TEXT("vehicle"); }

	TWeakObjectPtr<ACompanion> Companion;
	FString Vehicle;
	FString Token;
	FString Next;            // to take once this one is handed back
	int32 Flight = 0;        // counts them, so that a late answer to an earlier one is known
	bool bTaking = false;

	int32 View = 0;
	int32 Mode = 0;
	int32 Second = 0;        // the style of the second picture, or 0 for none: a camera's own style never is the second
	bool bLight = false;
	bool bWingViews = false;
	int32 Wingmen = 0;
	int32 Places = 0;
	FLook Looks[4];          // each view keeps the way it was turned
	bool bDragging = false;
	double Clicked = 0;

	FSticks Sent;
	double SentAt = 0;
	double Waiting = 0;      // since when an answer is awaited, or 0
	bool bSoon = false;      // something other than the sticks has changed
	bool bLost = false;
	FReply Last;
	FString Said;
	double SaidAt = 0;
};
