#include "Foresight.h"

DEFINE_LOG_CATEGORY_STATIC(LogHarisAhead, Log, All);

void FForesight::Add(FMotion& To, const FMotion& What, double Much)
{
	To.At += What.At * Much;
	To.Height += What.Height * Much;
	To.Yaw += What.Yaw * Much;
	To.Going += What.Going * Much;
	To.Climb += What.Climb * Much;
	To.Bank += What.Bank * Much;
}

void FForesight::Begin(FAttitude::EKind InKind, const FMotion& Truth, double InTime, double Present)
{
	Kind = InKind;
	Now = Handling::Begin(Kind, Truth);
	Time = InTime;
	Error = FMotion();
	bFar = bStopped = false;
	Past = { { Time, Now } };
	Now.At += Now.Going * FMath::Max(0.0, Present - Time) * 100;
	Time = FMath::Max(Time, Present);
	Past.Add({ Time, Now });
}

void FForesight::News(const FMotion& Truth, double At)
{
	int32 I = Past.Num() - 1;
	while (I > 0 && Past[I].Time > At)
	{
		--I;
	}
	FMotion Then = Past[I].Motion;
	if (I + 1 < Past.Num() && At > Past[I].Time)
	{
		FMotion Step = Past[I + 1].Motion;
		Add(Step, Then, -1);
		Add(Then, Step, (At - Past[I].Time) / (Past[I + 1].Time - Past[I].Time));
	}
	Error = Truth;
	Add(Error, Then, -1);
	Error.Yaw = FRotator::NormalizeAxis(Error.Yaw);
	// It ought to be moving by now and isn't. Only HARIS knows the ground, so the sticks don't push it until HARIS moves it again
	const bool bDriven = Kind == FAttitude::Ground || Kind == FAttitude::Water;
	bStopped = bDriven && Truth.Going.Size() < 0.2 && (bStopped || Then.Going.Size() > 2) && !FMath::IsNearlyZero(Sticks.Forward, 0.02);
	// HARIS moves things in steps, so that a stick counts for up to a step more or less there than here: that much is usual
	const double Speed = Truth.Going.Size();
	bFar = Error.At.Size() > (bFar ? 100 : 300) + 10 * Speed || FMath::Abs(Error.Yaw) > (bFar ? 8 : 20) || Error.Going.Size() > (bFar ? 1 : 2.5) + 0.1 * Speed;
	UE_LOG(LogHarisAhead, Verbose, TEXT("At %.2f shown to %.2f: off by %.2f m, %.2f m up, %.1f degrees, %.2f m/s%s%s"), At, Time, Error.At.Size() / 100, Error.Height, Error.Yaw, Error.Going.Size(), bFar ? TEXT(", far") : TEXT(""), bStopped ? TEXT(", stopped") : TEXT(""));
}

const FMotion& FForesight::Advance(double Present, double Seconds, double Rate)
{
	// Evenly, never back
	const double Next = Time + Rate * Seconds, Until = FMath::Max(Time, Next + (Present - Next) * (1 - FMath::Exp(-Seconds / 0.4)));
	FSticks Held = Sticks;
	Held.Forward = bStopped ? 0 : Sticks.Forward;
	while (Time < Until - 1e-9)
	{
		const double Step = FMath::Min(0.05, Until - Time);
		Handling::Step(Kind, Limits, Held, Step, Now);
		Time += Step;
	}
	// The past is put right as well, or the next news would find the same difference again
	const double Much = 1 - FMath::Exp(-Seconds * (bFar ? 5 : 1.2));
	Add(Now, Error, Much);
	for (FPast& One : Past)
	{
		Add(One.Motion, Error, Much);
	}
	FMotion Rest = Error;
	Add(Error, Rest, -Much);
	Past.Add({ Time, Now });
	while (Past.Num() > 2 && Past[1].Time < Time - 2 * FMath::Max(1.0, Rate))
	{
		Past.RemoveAt(0);
	}
	return Now;
}
