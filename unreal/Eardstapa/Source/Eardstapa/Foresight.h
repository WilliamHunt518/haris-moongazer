#pragma once

#include "Handling.h"

/**
 * Shows the pilot's own movement at once. HARIS moves a vehicle ten times a second, and its news has a way to go, so what
 * is shown is otherwise some 0.3 s behind the sticks. This works out from the sticks where HARIS will say that the vehicle is
 * now, by the same rules (Handling), and compares each news with where it had the vehicle at that moment. The difference goes
 * away steadily, and faster when it is large, such as at a shore that HARIS doesn't let a boat cross. HARIS stays the truth.
 */
class FForesight
{
public:
	/** From what HARIS last said, of that moment of the mission, to the present one. */
	void Begin(FAttitude::EKind Kind, const FMotion& Truth, double Time, double Present);
	void Hold(const FSticks& InSticks, const Handling::FLimits& InLimits) { Sticks = InSticks; Limits = InLimits; }

	/** HARIS had it there at that moment. */
	void News(const FMotion& Truth, double Time);

	/** Every frame: where it is at this moment of the mission. Seconds are real, and Rate is how much faster the mission goes. */
	const FMotion& Advance(double Present, double Seconds, double Rate);

	/** How far it was off at the last news, for the log. */
	double Off() const { return Error.At.Size() / 100; }

private:
	struct FPast { double Time; FMotion Motion; };
	static void Add(FMotion& To, const FMotion& What, double Much);

	FAttitude::EKind Kind = FAttitude::Air;
	Handling::FLimits Limits;
	FSticks Sticks;
	FMotion Now;
	FMotion Error;       // what is still to be made good
	double Time = 0;
	bool bFar = false;
	bool bStopped = false; // HARIS doesn't let it go on: a shore, or the water's edge
	TArray<FPast> Past;  // where it was shown, some seconds of it
};
