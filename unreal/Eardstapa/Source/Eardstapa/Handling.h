#pragma once

#include "Attitude.h"
#include "CoreMinimal.h"

/** Where a vehicle is and how it moves, as HARIS counts it. */
struct FMotion
{
	FVector2D At = FVector2D::ZeroVector;    // centimetres, as everything here: X east, Y south
	double Height = 0;                       // metres above the ground
	double Yaw = 0;                          // degrees: heading less 90
	FVector2D Going = FVector2D::ZeroVector; // metres a second, along X and Y
	double Climb = 0;                        // metres a second
	double Bank = 0;                         // of a jet, degrees, right side down
};

/** What the pilot holds, each from -1 to 1. */
struct FSticks
{
	double Forward = 0, Right = 0, Climb = 0, Turn = 0;
	bool IsLike(const FSticks& O) const { return FMath::IsNearlyEqual(Forward, O.Forward, 0.02) && FMath::IsNearlyEqual(Right, O.Right, 0.02) && FMath::IsNearlyEqual(Climb, O.Climb, 0.02) && FMath::IsNearlyEqual(Turn, O.Turn, 0.02); }
};

/**
 * How a vehicle that somebody flies answers the sticks: the same simple rules as step, jet and drive in HARIS's
 * HandFlightController.java. A fuller flight model goes here once HARIS has it. If the two differ, FForesight pulls what is
 * shown back to HARIS all the time.
 */
namespace Handling
{
	/** Of the scenario's handFlight block, in metres a second and metres. */
	struct FLimits { double Speed = 10, Lowest = 5, Highest = 120; };

	/** As it starts when somebody takes it over. */
	FMotion Begin(FAttitude::EKind Kind, FMotion Now);

	/** Seconds of the mission's time later. */
	void Step(FAttitude::EKind Kind, const FLimits& Limits, const FSticks& Sticks, double Seconds, FMotion& Motion);
}
