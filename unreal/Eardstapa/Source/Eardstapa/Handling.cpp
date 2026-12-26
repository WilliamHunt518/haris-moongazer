#include "Handling.h"

namespace
{
	// As in HandFlightController.java
	constexpr double MaxClimb = 3, MaxTurn = 60, Acceleration = 4;
	constexpr double JetMin = 45, JetMax = 160, JetCruise = 90, JetThrottle = 12, JetBank = 60, JetRoll = 90, JetClimb = 30, JetFloor = 40, JetCeiling = 3000, JetAcceleration = 20;

	FVector2D Ahead(double Yaw)
	{
		return FVector2D(FMath::Cos(FMath::DegreesToRadians(Yaw)), FMath::Sin(FMath::DegreesToRadians(Yaw)));
	}

	double Towards(double Now, double Wanted, double Most)
	{
		return Now + FMath::Clamp(Wanted - Now, -Most, Most);
	}
}

FMotion Handling::Begin(FAttitude::EKind Kind, FMotion Now)
{
	Now.Going = Kind == FAttitude::Jet ? Ahead(Now.Yaw) * JetCruise : FVector2D::ZeroVector;
	Now.Climb = Now.Bank = 0;
	return Now;
}

void Handling::Step(FAttitude::EKind Kind, const FLimits& Limits, const FSticks& Sticks, double Seconds, FMotion& M)
{
	if (Kind == FAttitude::Jet)
	{
		const double Speed = FMath::Clamp(M.Going.Size() + Sticks.Forward * JetThrottle * Seconds, JetMin, JetMax);
		M.Bank = Towards(M.Bank, FMath::Clamp(Sticks.Right + Sticks.Turn, -1.0, 1.0) * JetBank, JetRoll * Seconds);
		M.Yaw += FMath::RadiansToDegrees(9.81 * FMath::Tan(FMath::DegreesToRadians(M.Bank)) / Speed) * Seconds;
		M.Going = Ahead(M.Yaw) * Speed;
		M.Climb = Towards(M.Climb, Sticks.Climb * JetClimb, JetAcceleration * Seconds);
		M.Height = FMath::Clamp(M.Height + M.Climb * Seconds, JetFloor, JetCeiling);
		M.Climb = M.Height == JetFloor || M.Height == JetCeiling ? 0 : M.Climb;
	}
	else
	{
		const bool bDriven = Kind == FAttitude::Ground || Kind == FAttitude::Water;
		M.Yaw += Sticks.Turn * MaxTurn * Seconds;
		const FVector2D Front = Ahead(M.Yaw), Side(-Front.Y, Front.X);
		// A diagonal is no faster; and what is driven goes only the way it points, backwards at half the speed
		const FVector2D Wanted = bDriven ? Front * FMath::Max(Sticks.Forward, -0.5) * Limits.Speed : (Front * Sticks.Forward + Side * Sticks.Right).GetClampedToMaxSize(1) * Limits.Speed;
		M.Going.X = Towards(M.Going.X, Wanted.X, Acceleration * Seconds);
		M.Going.Y = Towards(M.Going.Y, Wanted.Y, Acceleration * Seconds);
		if (!bDriven)
		{
			const double Before = M.Height;
			M.Climb = Towards(M.Climb, Sticks.Climb * MaxClimb, Acceleration * Seconds);
			M.Height = FMath::Clamp(Before + M.Climb * Seconds, FMath::Min(Limits.Lowest, Before), FMath::Max(Limits.Highest, Before));
			M.Climb = M.Height == Before ? 0 : M.Climb;
		}
	}
	M.At += M.Going * Seconds * 100;
}
