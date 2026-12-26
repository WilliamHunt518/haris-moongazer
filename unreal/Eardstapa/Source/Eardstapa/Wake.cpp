#include "Wake.h"

#include "Materials/MaterialInstanceDynamic.h"
#include "Place.h"
#include "ProceduralMeshComponent.h"
#include "Vehicle.h"

namespace
{
	constexpr double Apart = 60;  // centimetres between marks
	constexpr double Lasts = 9;   // seconds
	constexpr int32 Most = 90;
}

AWake::AWake()
{
	Water = CreateDefaultSubobject<UProceduralMeshComponent>(TEXT("Water"));
	RootComponent = Water;
	Water->SetCollisionEnabled(ECollisionEnabled::NoCollision);
	Water->SetCastShadow(false);
}

void AWake::Follow(const AVehicle& Boat, const APlace& Place, double Seconds)
{
	if (!Foam)
	{
		UMaterialInterface* Made = LoadObject<UMaterialInterface>(nullptr, TEXT("/Game/Look/Foam.Foam"), nullptr, LOAD_NoWarn);
		if (!Made)
		{
			return;
		}
		Foam = UMaterialInstanceDynamic::Create(Made, this);
	}
	Foam->SetVectorParameterValue(TEXT("Color"), FLinearColor(0.5f, 0.55f, 0.58f) * (Boat.IsNight() ? 0.08f : 1.f));
	const FRotator Way(0, Boat.GetActorRotation().Yaw, 0);
	const FVector At = Boat.GetActorLocation();
	const double Fast = Boat.Going().Size2D() / 100;
	for (FMark& Mark : Marks)
	{
		Mark.Age += Seconds;
	}
	while (!Marks.IsEmpty() && Marks.Last().Age > Lasts)
	{
		Marks.Pop();
	}
	if (!Marks.IsEmpty() && FVector::Dist(Marks[0].At, At) > 3000)
	{
		Marks.Empty();
	}
	const FMark Now{ At, Way.RotateVector(FVector::RightVector), Fast, 0 };
	if (Marks.IsEmpty() || FVector::Dist2D(Marks[0].At, At) > Apart)
	{
		Marks.Insert(Now, 0);
		Marks.SetNum(FMath::Min(Marks.Num(), Most));
	}
	// Three ribbons through the marks: one from each side of the bow, and the churned water in the middle
	TArray<FVector> Points;
	TArray<FLinearColor> Tints;
	TArray<int32> Corners;
	const FVector Ahead = Way.Vector() * 260;
	for (int32 Ribbon = -1; Ribbon <= 1; ++Ribbon)
	{
		int32 Before = -1;
		for (int32 I = -1; I < Marks.Num(); ++I)
		{
			const FMark& Mark = I < 0 ? Now : Marks[I];
			const double Strong = FMath::Clamp(Mark.Fast / 4, 0.0, 1.0) * FMath::Square(1 - Mark.Age / Lasts);
			double Off, Half, White;
			FVector From = Mark.At;
			if (Ribbon)
			{
				From += Ahead; // the bow was there
				Off = Ribbon * (35 + 95 * FMath::Min(1.0, Mark.Age / 0.5) + 75 * Mark.Age);
				Half = 26 + 18 * Mark.Age;
				White = 0.95 * Strong;
			}
			else
			{
				From -= Mark.Right.Cross(FVector::UpVector) * 360;
				Off = 0;
				Half = 55 + 22 * Mark.Age;
				White = Strong;
			}
			for (const double Edge : { -1.0, 0.0, 1.0 })
			{
				FVector Point = From + Mark.Right * (Off + Edge * Half);
				Point.Z = Place.GroundAt(Point.X, Point.Y) + 13 + (Ribbon && Edge == 0 ? 14 * White * FMath::Exp(-Mark.Age / 0.8) : 0);
				Points.Add(Point);
				Tints.Add(FLinearColor(Edge == 0 ? White : 0, 0, 0));
			}
			const int32 Here = Points.Num() - 3;
			if (Before >= 0)
			{
				for (const int32 K : { 0, 1 })
				{
					Corners.Append({ Before + K, Here + K, Here + K + 1, Before + K, Here + K + 1, Before + K + 1 });
				}
			}
			Before = Here;
		}
	}
	TArray<FVector> Normals;
	Normals.Init(FVector::UpVector, Points.Num());
	Water->CreateMeshSection_LinearColor(0, Points, Corners, Normals, TArray<FVector2D>(), Tints, TArray<FProcMeshTangent>(), false, false);
	Water->SetMaterial(0, Foam);
}
