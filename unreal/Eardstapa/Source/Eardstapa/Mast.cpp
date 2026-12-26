#include "Mast.h"

#include "Parts.h"
#include "Place.h"

DEFINE_LOG_CATEGORY_STATIC(LogHarisMast, Log, All);

namespace
{
	constexpr double Fastest = 60;   // degrees a second
	constexpr double Near = 2500;    // centimetres: the trees that would hide much
	constexpr double Longest = 3000; // centimetres: as long as a mast on a trailer gets
	constexpr double Hardest = 150;  // degrees a second, a second
}

AMast::AMast()
{
	RootComponent = CreateDefaultSubobject<USceneComponent>(TEXT("Top"));
	Foot = CreateDefaultSubobject<USceneComponent>(TEXT("Foot"));
	Foot->SetupAttachment(RootComponent);
	Neck = CreateDefaultSubobject<USceneComponent>(TEXT("Neck"));
	Neck->SetupAttachment(RootComponent);
	Head = CreateDefaultSubobject<USceneComponent>(TEXT("Head"));
	Head->SetupAttachment(Neck);
}

void AMast::Stand(const FVector& Wanted, const APlace& Place)
{
	if (Wanted.Equals(Stood, 1))
	{
		return;
	}
	Stood = Wanted;
	const double Ground = Place.GroundAt(Wanted.X, Wanted.Y);
	FVector Top = Wanted;
	for (int32 I = 0; I < Place.Trees.Num(); ++I)
	{
		if (FVector2D(Place.Trees[I] - Wanted).SizeSquared() < FMath::Square(Near + Place.Trees[I].Z))
		{
			Top.Z = FMath::Max(Top.Z, Place.Tops[I] + 150);
		}
	}
	Top.Z = FMath::Min(Top.Z, FMath::Max(Wanted.Z, Ground + Longest));
	if (Top.Z > Wanted.Z)
	{
		UE_LOG(LogHarisMast, Display, TEXT("The hub is among trees: its mast is %.0f m high instead of %.0f"), (Top.Z - Ground) / 100, (Wanted.Z - Ground) / 100);
	}
	SetActorLocation(Top);
	TArray<USceneComponent*> Old;
	Foot->GetChildrenComponents(true, Old);
	for (USceneComponent* One : Old)
	{
		One->DestroyComponent();
	}
	using namespace Parts;
	const int32 Kind = APlace::Vehicle;
	const FLinearColor Steel(0.45f, 0.47f, 0.49f), Dark(0.02f, 0.02f, 0.025f), White(0.75f, 0.77f, 0.78f);
	const double Tall = FMath::Max(1.0, (Top.Z - Ground) / 100);
	Rod(Foot, Kind, FVector(0, 0, -Tall - 0.3), FVector(0, 0, -0.22), 0.11, Steel);
	Add(Foot, Kind, Cube, FVector(0, 0, -Tall + 0.05), FVector(0.7, 0.7, 0.25), FLinearColor(0.3f, 0.3f, 0.29f));  // its footing
	Add(Foot, Kind, Cube, FVector(-0.16, 0, -Tall + 1.3), FVector(0.22, 0.4, 0.6), White);                         // and its box
	if (Neck->GetNumChildrenComponents() < 2)
	{
		Add(Neck, Kind, Drum, FVector(0, 0, -0.17), FVector(0.2, 0.2, 0.1), Dark);
		for (const double Side : { -1.0, 1.0 })
		{
			Add(Neck, Kind, Cube, FVector(0, Side * 0.13, -0.04), FVector(0.1, 0.03, 0.24), Dark);
		}
		Add(Head, Kind, Cube, FVector(-0.05, 0, 0), FVector(0.36, 0.22, 0.2), White);
		Rod(Head, Kind, FVector(0.12, 0, 0), FVector(0.19, 0, 0), 0.13, Dark);
	}
}

void AMast::FAxis::To(double NewGoal, double Seconds, bool bRound)
{
	const auto Between = [bRound](double From, double To) { return bRound ? FMath::FindDeltaAngleDegrees(From, To) : To - From; };
	if (Seconds <= 0)
	{
		return;
	}
	// Along with the target, unless it is another one
	const double Moves = Between(Goal, NewGoal) / Seconds;
	Going = FMath::Lerp(Going, FMath::Abs(Moves) < 1.5 * Fastest ? Moves : 0, 1 - FMath::Exp(-Seconds / 0.15));
	Goal = NewGoal;
	const double Left = Between(At, Goal), Far = FMath::Abs(Left);
	// Slow enough to be able to stop there, and gently over the last of it
	const double Wanted = Going + FMath::Sign(Left) * FMath::Min3(Fastest, FMath::Sqrt(2 * 0.7 * Hardest * Far), Far / 0.2);
	Speed = FMath::Clamp(FMath::FInterpConstantTo(Speed, Wanted, Seconds, Hardest), -Fastest, Fastest);
	At += Speed * Seconds;
}

double AMast::Zoom() const
{
	const double Off = FMath::Max(FMath::Abs(FMath::FindDeltaAngleDegrees(Yaw.At, Yaw.Goal)), 1.8 * FMath::Abs(Pitch.Goal - Pitch.At));
	return !bOnto || Off < 0.5 ? 30 : Off > 35 ? 1 : FMath::Clamp(0.7 * FMath::Tan(FMath::DegreesToRadians(35.0)) / FMath::Tan(FMath::DegreesToRadians(Off)), 1.0, 30.0);
}

void AMast::Turn(const FVector* Target, double Seconds)
{
	bOnto = Target != nullptr;
	if (Target)
	{
		const FRotator To = (*Target - GetActorLocation()).Rotation();
		Yaw.To(To.Yaw, Seconds, true);
		Pitch.To(FMath::Clamp(To.Pitch, -60.0, 85.0), Seconds, false);
	}
	else
	{
		Yaw.To(Yaw.At + 8 * FMath::Min(Seconds, 0.1) + Yaw.Speed * 0.2, Seconds, true);
		Pitch.To(3, Seconds, false);
	}
	Yaw.At = FRotator::NormalizeAxis(Yaw.At);
	Neck->SetRelativeRotation(FRotator(0, Yaw.At, 0));
	Head->SetRelativeRotation(FRotator(Pitch.At, 0, 0));
}
