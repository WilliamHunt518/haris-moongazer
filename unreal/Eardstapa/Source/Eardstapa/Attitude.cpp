#include "Attitude.h"

namespace
{
	constexpr double Gravity = 9.81;
	constexpr double Hover = 1900; // degrees a second: slower than real rotors, which would only flicker
}

void FAttitude::Follow(const FVector& Going, double Yaw, double Swinging, double Seconds)
{
	if (Seconds <= 0)
	{
		return;
	}
	const FVector Now = FRotator(0, Yaw, 0).UnrotateVector(Going) / 100;
	Gain = FMath::Lerp((Now - Was) / Seconds, Gain, FMath::Exp(-Seconds / 0.3));
	Was = Now;
	// What pushes it to the right in a bend
	const double Bend = Now.X * FMath::DegreesToRadians(Swinging);
	double WantPitch = 0, WantRoll = 0;
	const bool bFlies = Kind == Air || Kind == Helicopter;
	if (bFlies)
	{
		// It leans the way it is pushed: against the air, which grows with its speed, and to gain speed
		WantPitch = -FMath::RadiansToDegrees(FMath::Atan((0.17 * Now.X + 0.6 * Gain.X) / Gravity));
		WantRoll = FMath::RadiansToDegrees(FMath::Atan((0.17 * Now.Y + 0.6 * Gain.Y + 0.8 * Bend) / Gravity));
	}
	else if (Kind == Jet)
	{
		// It points nearly where it goes, and banks as far as the bend asks for
		WantPitch = Now.X > 15 ? 2 + FMath::RadiansToDegrees(FMath::Atan2(Now.Z, Now.X)) : 0;
		WantRoll = FMath::RadiansToDegrees(FMath::Atan(Bend / Gravity));
	}
	else if (Kind == Water)
	{
		WantPitch = FMath::Min(4.0, 0.5 * Now.X); // the bow lifts, and a boat leans into a bend
		WantRoll = 2.5 * Bend;
	}
	else
	{
		WantPitch = 0.8 * Gain.X; // a truck sits back when it starts, and leans out of a bend
		WantRoll = -0.8 * Bend;
	}
	const double Most = Kind == Jet ? 75 : Kind == Air ? 22 : Kind == Helicopter ? 16 : 6, Keep = FMath::Exp(-Seconds / (Kind == Helicopter ? 0.5 : Kind == Jet ? 0.35 : 0.25)); // a heavy one takes its time
	Pitch = FMath::Lerp(FMath::Clamp(WantPitch, -Most, Most), Pitch, Keep);
	Roll = FMath::Lerp(FMath::Clamp(WantRoll, -Most, Most), Roll, Keep);
	Rotors = bFlies ? (Kind == Helicopter ? 0.55 : 1) * Hover * FMath::Clamp(1 + 0.05 * Now.Z + 0.01 * (FMath::Abs(Pitch) + FMath::Abs(Roll)), 0.7, 1.5) : 0;
}
